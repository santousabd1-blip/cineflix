package com.cineflix.movie;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private final String BASE = "https://cineflix-ib2u.onrender.com";
    private String sessionCookie = "", username = "";
    private SharedPreferences prefs;

    private LinearLayout root, content, bottomNav;
    private FrameLayout mainFrame, miniContainer, heroContainer;
    private EditText usernameInput, passwordInput, searchInput;
    private TextView messageText;
    private CheckBox rememberCheck;
    private JSONArray movies = new JSONArray(), categories = new JSONArray();
    private String currentPage = "Home";

    private ExoPlayer player;
    private PlayerView playerView;
    private JSONObject currentMovie;

    private FrameLayout playerOverlay;
    private SeekBar seekBar, volumeBar;
    private TextView currentTimeText, totalTimeText, speedBtn;
    private ImageButton centerPlayPauseBtn, miniPlayBtn;
    private AudioManager audioManager;

    private boolean miniMode = false, fullscreen = false, inPip = false;
    private boolean isSeeking = false, controlsVisible = true, isTransitioning = false;
    private int previousOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
    private int heroIndex = 0;
    private int speedIndex = 0;
    private final float[] speeds = {1.0f, 1.25f, 1.5f, 2.0f};

    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final int BG = 0xFF08080D, CARD = 0xFF171720, RED = 0xFFE50914;
    private final int WHITE = Color.WHITE, GREY = 0xFFAAAAAA;

    private float miniDownX, miniDownY, miniStartX, miniStartY;
    private boolean miniMoved = false;

    private final LruCache<String, Bitmap> imageCache = new LruCache<String, Bitmap>(
            Math.max(4 * 1024 * 1024, (int) (Runtime.getRuntime().maxMemory() / 8))) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private final Runnable hideControlsRunnable = () -> {
        if (playerOverlay != null && player != null && player.isPlaying()) {
            playerOverlay.setVisibility(View.GONE);
            controlsVisible = false;
        }
    };

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && seekBar != null && !isSeeking) {
                long duration = player.getDuration();
                long position = player.getCurrentPosition();
                if (duration > 0 && duration != C.TIME_UNSET) {
                    long clampedPos = Math.max(0L, Math.min(position, duration));
                    seekBar.setProgress((int) (clampedPos * 1000L / duration));
                    if (currentTimeText != null) currentTimeText.setText(formatTime(clampedPos));
                    if (totalTimeText != null) totalTimeText.setText(formatTime(duration));
                    saveWatchPosition(currentMovie, clampedPos, duration);
                }
            }
            handler.removeCallbacks(this);
            handler.postDelayed(this, 500);
        }
    };

    private final Runnable heroSlideRunnable = new Runnable() {
        @Override
        public void run() {
            if (!"Home".equals(currentPage) || movies == null || movies.length() <= 1 || heroContainer == null) {
                return;
            }
            heroIndex = (heroIndex + 1) % Math.min(movies.length(), 6);
            JSONObject next = movies.optJSONObject(heroIndex);
            if (next != null) {
                animateHeroUpdate(next);
            }
            handler.postDelayed(this, 4500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("cineflix_login", MODE_PRIVATE);
        sessionCookie = prefs.getString("cookie", "");
        username = prefs.getString("username", "");
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        showLoading();
        request("GET", "/api/visitor/status", null, result -> {
            try {
                JSONObject data = new JSONObject(result == null ? "{}" : result);
                if (data.optBoolean("loggedIn")) {
                    username = data.optString("username", username);
                    showHome();
                } else {
                    clearSavedLogin();
                    showLogin();
                }
            } catch (Exception e) {
                if (sessionCookie.isEmpty()) showLogin();
                else showConnectionError();
            }
        });
    }

    private interface ResultCallback {
        void done(String result);
    }

    private void request(String method, String path, JSONObject body, ResultCallback callback) {
        executor.execute(() -> {
            String result = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(BASE + path).openConnection();
                connection.setRequestMethod(method);
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty("Accept", "application/json");
                if (!sessionCookie.isEmpty()) connection.setRequestProperty("Cookie", sessionCookie);
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream os = connection.getOutputStream()) {
                        os.write(body.toString().getBytes("UTF-8"));
                    }
                }
                String setCookie = connection.getHeaderField("Set-Cookie");
                if (setCookie != null) sessionCookie = setCookie.split(";")[0];
                int code = connection.getResponseCode();
                InputStream input = code >= 200 && code < 400 ? connection.getInputStream() : connection.getErrorStream();
                if (input != null) {
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    result = output.toString("UTF-8");
                    input.close();
                }
            } catch (Exception ignored) {
                result = null;
            } finally {
                if (connection != null) connection.disconnect();
            }
            String finalResult = result;
            handler.post(() -> {
                if (callback != null) callback.done(finalResult);
            });
        });
    }

    private void clearSavedLogin() {
        sessionCookie = "";
        username = "";
        prefs.edit().remove("cookie").remove("username").apply();
    }

    private void saveWatchPosition(JSONObject movie, long position, long duration) {
        if (movie == null || prefs == null || duration <= 0) return;
        String key = "pos_" + movie.optString("title", "").trim();
        if (key.length() <= 4) return;
        if (position > duration - 10000L || position < 5000L) {
            prefs.edit().remove(key).apply();
        } else {
            prefs.edit().putLong(key, position).apply();
        }
    }

    private long getSavedPosition(JSONObject movie) {
        if (movie == null || prefs == null) return 0L;
        String key = "pos_" + movie.optString("title", "").trim();
        return prefs.getLong(key, 0L);
    }

    private void showConnectionError() {
        handler.removeCallbacks(heroSlideRunnable);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(BG);
        box.setPadding(dp(25), dp(20), dp(25), dp(20));
        box.addView(text("CINEFLIX", 35, RED, true));
        addSpace(box, 15);
        box.addView(text("Connection problem. Please try again.", 15, WHITE, false));
        addSpace(box, 20);
        Button retry = button("RETRY");
        box.addView(retry);
        retry.setOnClickListener(v -> {
            showLoading();
            request("GET", "/api/visitor/status", null, r -> {
                try {
                    JSONObject d = new JSONObject(r == null ? "{}" : r);
                    if (d.optBoolean("loggedIn")) showHome();
                    else showLogin();
                } catch (Exception e) {
                    showConnectionError();
                }
            });
        });
        setContentView(box);
    }

    private void showLoading() {
        LinearLayout loading = new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER);
        loading.setBackgroundColor(BG);
        loading.addView(text("CINEFLIX", 36, RED, true));
        ProgressBar progress = new ProgressBar(this);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(45), dp(45));
        pp.topMargin = dp(20);
        loading.addView(progress, pp);
        setContentView(loading);
    }

    private void showLogin() {
        handler.removeCallbacks(heroSlideRunnable);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER);
        outer.setBackgroundColor(BG);
        outer.setPadding(dp(24), dp(20), dp(24), dp(20));
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(layout);
        layout.addView(text("CINEFLIX", 39, RED, true));
        addSpace(layout, 5);
        layout.addView(text("YOUR MOVIE WORLD", 12, GREY, true));
        addSpace(layout, 45);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(24), dp(20), dp(24));
        panel.setBackground(gradient(CARD, CARD, 18));
        panel.addView(text("Welcome Back", 27, WHITE, true));
        addSpace(panel, 7);
        panel.addView(text("Sign in to continue watching", 13, GREY, false));
        addSpace(panel, 25);

        usernameInput = edit("Username");
        passwordInput = edit("Password");
        passwordInput.setInputType(129);
        panel.addView(usernameInput);
        addSpace(panel, 14);
        panel.addView(passwordInput);
        addSpace(panel, 12);

        rememberCheck = new CheckBox(this);
        rememberCheck.setText("Remember me  •  Save Login");
        rememberCheck.setTextColor(WHITE);
        rememberCheck.setButtonTintList(ColorStateList.valueOf(RED));
        rememberCheck.setChecked(true);
        panel.addView(rememberCheck);
        addSpace(panel, 20);

        Button login = button("SIGN IN");
        panel.addView(login);
        messageText = text("", 13, RED, false);
        messageText.setGravity(Gravity.CENTER);
        panel.addView(messageText);
        login.setOnClickListener(v -> doLogin(login));

        layout.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        addSpace(layout, 25);
        layout.addView(text("CINEFLIX  •  PREMIUM MOVIE EXPERIENCE", 10, GREY, true));
        outer.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(outer);
    }

    private void doLogin(Button login) {
        String user = usernameInput.getText().toString().trim();
        String pass = passwordInput.getText().toString();
        if (user.isEmpty() || pass.isEmpty()) {
            messageText.setText("Enter username and password");
            return;
        }
        login.setEnabled(false);
        login.setText("PLEASE WAIT...");
        try {
            JSONObject body = new JSONObject();
            body.put("username", user);
            body.put("password", pass);
            request("POST", "/api/visitor/login", body, result -> {
                login.setEnabled(true);
                login.setText("SIGN IN");
                try {
                    JSONObject data = new JSONObject(result == null ? "{}" : result);
                    if (data.optBoolean("success")) {
                        username = data.optString("username", user);
                        if (rememberCheck.isChecked() && !sessionCookie.isEmpty()) {
                            prefs.edit().putString("cookie", sessionCookie)
                                    .putString("username", username).apply();
                        } else {
                            clearSavedLogin();
                        }
                        showHome();
                    } else {
                        messageText.setText(data.optString("error", "Login failed"));
                    }
                } catch (Exception e) {
                    messageText.setText("Connection failed");
                }
            });
        } catch (Exception e) {
            login.setEnabled(true);
            login.setText("SIGN IN");
        }
    }

    private void showHome() {
        currentPage = "Home";
        mainFrame = new FrameLayout(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(0xFF0A0A0F);
        header.setPadding(dp(14), dp(11), dp(14), dp(11));

        TextView menuBtn = text("☰", 20, WHITE, true);
        menuBtn.setPadding(0, 0, dp(12), 0);
        menuBtn.setOnClickListener(v -> showCategories());
        header.addView(menuBtn);

        header.addView(text("CINE", 21, WHITE, true));
        header.addView(text("FLIX", 21, RED, true));

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));

        TextView searchBtn = text("⌕", 22, WHITE, true);
        searchBtn.setPadding(dp(8), 0, dp(14), 0);
        searchBtn.setOnClickListener(v -> showSearch());
        header.addView(searchBtn);

        TextView profile = text("●", 22, RED, true);
        profile.setOnClickListener(v -> showProfile());
        header.addView(profile);

        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(8), dp(14), dp(25));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        bottomNav = new LinearLayout(this);
        bottomNav.setGravity(Gravity.CENTER);
        bottomNav.setBackgroundColor(0xFF111116);
        bottomNav.setPadding(0, dp(7), 0, dp(7));
        root.addView(bottomNav);

        mainFrame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        setContentView(mainFrame);
        updateNav();
        loadMovies();
    }

    private void updateNav() {
        if (bottomNav == null) return;
        bottomNav.removeAllViews();
        addNav("⌂", "Home");
        addNav("▦", "Categories");
        addNav("⌕", "Search");
        addNav("●", "Profile");
    }

    private void addNav(String icon, String name) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(0, dp(3), 0, dp(3));
        int color = currentPage.equals(name) ? RED : GREY;
        TextView iconView = text(icon, 21, color, true);
        iconView.setGravity(Gravity.CENTER);
        TextView label = text(name, 11, color, true);
        label.setGravity(Gravity.CENTER);
        item.addView(iconView);
        item.addView(label);
        item.setOnClickListener(v -> {
            if (name.equals("Home")) showHomePage();
            if (name.equals("Categories")) showCategories();
            if (name.equals("Search")) showSearch();
            if (name.equals("Profile")) showProfile();
        });
        bottomNav.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void loadMovies() {
        content.removeAllViews();
        content.addView(text("Loading movies...", 15, GREY, false));
        request("GET", "/api/movies", null, result -> {
            if (content == null) return;
            if (result == null) {
                content.removeAllViews();
                content.addView(text("Could not load movies", 14, RED, false));
                return;
            }
            try {
                movies = new JSONArray(result);
                request("GET", "/api/categories", null, categoryResult -> {
                    try {
                        categories = new JSONArray(categoryResult == null ? "[]" : categoryResult);
                    } catch (Exception e) {
                        categories = new JSONArray();
                    }
                    if (currentPage.equals("Home")) showHomePage();
                });
            } catch (Exception e) {
                content.removeAllViews();
                content.addView(text("Movie data error", 14, RED, false));
            }
        });
    }

    private void showHomePage() {
        if (content == null) return;
        currentPage = "Home";
        handler.removeCallbacks(heroSlideRunnable);
        content.removeAllViews();
        updateNav();

        if (mainFrame != null && mainFrame.getParent() == null) {
            setContentView(mainFrame);
        }

        if (movies.length() > 0) {
            heroIndex = Math.min(heroIndex, movies.length() - 1);
            JSONObject hero = movies.optJSONObject(heroIndex);
            if (hero != null) {
                heroContainer = buildHeroCarousel(hero);
                content.addView(heroContainer);
                addSpace(content, 20);
                if (movies.length() > 1) {
                    handler.postDelayed(heroSlideRunnable, 4500);
                }
            }
            addSectionTitle("Top 10 Today");
            addSpace(content, 10);
            addTop10Row(movies);
            addSpace(content, 22);
        }

        addRecommendedHeader("Recommended for You");
        addSpace(content, 10);
        addSectionRow(movies);
        addSpace(content, 22);

        addSectionTitle("Trending Now");
        addSpace(content, 10);
        addSectionRow(movies);
        addSpace(content, 22);

        for (int i = 0; i < categories.length(); i++) {
            String category = categories.optString(i);
            JSONArray filtered = new JSONArray();
            for (int j = 0; j < movies.length(); j++) {
                JSONObject movie = movies.optJSONObject(j);
                if (movie == null) continue;
                String cat = movie.optString("category", movie.optString("genre", ""));
                if (cat.equalsIgnoreCase(category)) filtered.put(movie);
            }
            if (filtered.length() > 0) {
                addSectionTitle(category);
                addSpace(content, 10);
                addSectionRow(filtered);
                addSpace(content, 22);
            }
        }
        showMiniPlayer();
    }

    private FrameLayout buildHeroCarousel(JSONObject movie) {
        FrameLayout banner = new FrameLayout(this);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int bannerH = Math.min(dp(255), Math.max(dp(200), Math.round((screenW - dp(28)) * 0.60f)));
        banner.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bannerH));
        banner.setClipToOutline(true);

        GradientDrawable shell = new GradientDrawable();
        shell.setColor(CARD);
        shell.setCornerRadius(dp(16));
        shell.setStroke(dp(1), 0x26FFFFFF);
        banner.setBackground(shell);

        ImageView backdrop = new ImageView(this);
        backdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        banner.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));

        String posterUrl = movie.optString("posterUrl", "");
        if (!posterUrl.isEmpty()) loadImage(backdrop, posterUrl);

        GradientDrawable scrim = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x2208080D, 0x8808080D, 0xF508080D});
        View overlay = new View(this);
        overlay.setBackground(scrim);
        banner.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(16), dp(14), dp(16), dp(16));

        TextView badge = text("FEATURED #" + (heroIndex + 1), 10, WHITE, true);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(RED);
        badgeBg.setCornerRadius(dp(4));
        badge.setBackground(badgeBg);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.bottomMargin = dp(8);
        info.addView(badge, bp);

        TextView title = text(movie.optString("title", "CineFlix Original"), 21, WHITE, true);
        title.setMaxLines(2);
        info.addView(title);

        String meta = movie.optString("category", movie.optString("genre", "Movie"));
        TextView sub = text(meta + "  •  HD", 12, 0xFFD0D0D8, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        sp.topMargin = dp(4);
        sp.bottomMargin = dp(12);
        info.addView(sub, sp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        Button playBtn = new Button(this);
        playBtn.setText("▶  Play Now");
        playBtn.setTextColor(WHITE);
        playBtn.setTextSize(13);
        playBtn.setAllCaps(false);
        playBtn.setBackground(gradient(RED, 0xFFB20710, 8));
        playBtn.setPadding(dp(16), 0, dp(16), 0);
        actions.addView(playBtn, new LinearLayout.LayoutParams(-2, dp(38)));
        playBtn.setOnClickListener(v -> {
            handler.removeCallbacks(heroSlideRunnable);
            playMovie(movie);
        });

        TextView detailsBtn = text("Details", 13, WHITE, true);
        detailsBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable detailsBg = new GradientDrawable();
        detailsBg.setColor(0x881C1C26);
        detailsBg.setCornerRadius(dp(8));
        detailsBg.setStroke(dp(1), 0x33FFFFFF);
        detailsBtn.setBackground(detailsBg);
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(-2, -2);
        dpLp.leftMargin = dp(10);
        actions.addView(detailsBtn, dpLp);
        detailsBtn.setOnClickListener(v -> {
            handler.removeCallbacks(heroSlideRunnable);
            showDetails(movie);
        });

        info.addView(actions);
        banner.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.END);
        int dotCount = Math.min(movies.length(), 6);
        for (int i = 0; i < dotCount; i++) {
            View dot = new View(this);
            int w = (i == heroIndex) ? dp(16) : dp(6);
            GradientDrawable dBg = new GradientDrawable();
            dBg.setColor(i == heroIndex ? RED : 0x66FFFFFF);
            dBg.setCornerRadius(dp(4));
            dot.setBackground(dBg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, dp(6));
            lp.leftMargin = dp(4);
            dots.addView(dot, lp);
        }
        FrameLayout.LayoutParams dotsLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        dotsLp.rightMargin = dp(16);
        dotsLp.bottomMargin = dp(20);
        banner.addView(dots, dotsLp);

        banner.setOnClickListener(v -> {
            handler.removeCallbacks(heroSlideRunnable);
            showDetails(movie);
        });
        return banner;
    }

    private void animateHeroUpdate(JSONObject nextMovie) {
        if (heroContainer == null || content == null) return;
        int idx = content.indexOfChild(heroContainer);
        if (idx < 0) return;

        heroContainer.animate()
                .alpha(0.15f)
                .translationX(-dp(12))
                .setDuration(180)
                .withEndAction(() -> {
                    if (!"Home".equals(currentPage) || content == null) return;
                    FrameLayout updated = buildHeroCarousel(nextMovie);
                    updated.setAlpha(0.15f);
                    updated.setTranslationX(dp(12));
                    content.removeViewAt(idx);
                    content.addView(updated, idx);
                    heroContainer = updated;
                    updated.animate()
                            .alpha(1f)
                            .translationX(0f)
                            .setDuration(220)
                            .start();
                })
                .start();
    }

    private void addTop10Row(JSONArray list) {
        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        horizontal.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        int limit = Math.min(list.length(), 10);
        for (int i = 0; i < limit; i++) {
            JSONObject movie = list.optJSONObject(i);
            if (movie == null) continue;

            FrameLayout item = new FrameLayout(this);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(162), dp(126));
            ip.rightMargin = dp(12);
            item.setLayoutParams(ip);

            TextView rank = text(String.valueOf(i + 1), 54, 0x33FFFFFF, true);
            FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            rp.leftMargin = dp(2);
            rp.bottomMargin = -dp(6);
            item.addView(rank, rp);

            LinearLayout card = movieCard(movie);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(126), -1, Gravity.END);
            card.setLayoutParams(cp);
            item.addView(card);

            row.addView(item);
        }

        horizontal.addView(row);
        content.addView(horizontal);
    }

    private void addRecommendedHeader(String title) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        View accent = new View(this);
        accent.setBackgroundColor(RED);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(3), dp(16));
        ap.rightMargin = dp(8);
        row.addView(accent, ap);

        TextView t = text(title, 16, WHITE, true);
        TextView seeAll = text("See All ›", 12, 0xFFFF5A63, true);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(seeAll);
        seeAll.setOnClickListener(v -> showCategories());
        content.addView(row);
    }

    private void addSectionTitle(String title) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        View accent = new View(this);
        accent.setBackgroundColor(RED);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(3), dp(16));
        ap.rightMargin = dp(8);
        row.addView(accent, ap);

        row.addView(text(title, 16, WHITE, true));
        content.addView(row);
    }

    private void addSectionRow(JSONArray list) {
        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        horizontal.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < list.length(); i++) {
            JSONObject movie = list.optJSONObject(i);
            if (movie != null) row.addView(movieCard(movie));
        }
        horizontal.addView(row);
        content.addView(horizontal);
    }

    private LinearLayout movieCard(JSONObject movie) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipToOutline(true);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(CARD);
        cardBg.setCornerRadius(dp(12));
        cardBg.setStroke(dp(1), 0x1FFFFFFF);
        card.setBackground(cardBg);

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(152), -2);
        cp.rightMargin = dp(11);

        FrameLayout poster = new FrameLayout(this);
        poster.setBackgroundColor(0xFF23232E);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.addView(image, new FrameLayout.LayoutParams(-1, dp(104)));

        String cat = movie.optString("category", movie.optString("genre", ""));
        if (!cat.isEmpty()) {
            TextView tag = text(cat.toUpperCase(), 9, WHITE, true);
            tag.setPadding(dp(6), dp(2), dp(6), dp(2));
            GradientDrawable tagBg = new GradientDrawable();
            tagBg.setColor(0xB808080D);
            tagBg.setCornerRadius(dp(4));
            tag.setBackground(tagBg);
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            tp.leftMargin = dp(6);
            tp.bottomMargin = dp(6);
            poster.addView(tag, tp);
        }

        card.addView(poster);

        String url = movie.optString("posterUrl", "");
        if (!url.isEmpty()) loadImage(image, url);

        TextView title = text(movie.optString("title", "Movie"), 13, WHITE, true);
        title.setMaxLines(1);
        title.setPadding(dp(9), dp(8), dp(9), dp(8));
        card.addView(title);

        card.setOnClickListener(v -> showDetails(movie));
        card.setLayoutParams(cp);
        return card;
    }

    private void loadImage(ImageView image, String path) {
        String url = path.startsWith("http") ? path : BASE + path;
        image.setTag(url);

        Bitmap cached = imageCache.get(url);
        if (cached != null) {
            image.setImageBitmap(cached);
            return;
        }

        executor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(12000);
                if (!sessionCookie.isEmpty()) connection.setRequestProperty("Cookie", sessionCookie);
                Bitmap bitmap;
                try (InputStream input = connection.getInputStream()) {
                    bitmap = BitmapFactory.decodeStream(input);
                }
                if (bitmap != null) {
                    imageCache.put(url, bitmap);
                    handler.post(() -> {
                        if (url.equals(image.getTag())) image.setImageBitmap(bitmap);
                    });
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void showDetails(JSONObject movie) {
        handler.removeCallbacks(heroSlideRunnable);
        currentPage = "Details";
        content.removeAllViews();
        updateNav();

        TextView back = text("‹  Back", 17, WHITE, true);
        content.addView(back);
        back.setOnClickListener(v -> showHomePage());

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(240));
        pp.topMargin = dp(12);
        content.addView(poster, pp);

        String posterUrl = movie.optString("posterUrl", "");
        if (!posterUrl.isEmpty()) loadImage(poster, posterUrl);

        addSpace(content, 14);
        content.addView(text(movie.optString("title", "Movie"), 24, WHITE, true));
        addSpace(content, 8);
        content.addView(text(movie.optString("category", movie.optString("genre", "Movie")), 13, RED, true));
        addSpace(content, 12);
        content.addView(text(movie.optString("description", "Enjoy this movie on CineFlix."), 14, GREY, false));
        addSpace(content, 18);

        long resumePos = getSavedPosition(movie);
        String label = resumePos > 0 ? "▶  RESUME (" + formatTime(resumePos) + ")" : "▶  PLAY MOVIE";
        Button play = button(label);
        content.addView(play);
        play.setOnClickListener(v -> playMovie(movie));
        showMiniPlayer();
    }

    private void createPlayer(String videoUrl, long resumePos) throws Exception {
        releasePlayer();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(20000)
                .setReadTimeoutMs(30000)
                .setAllowCrossProtocolRedirects(true);
        HashMap<String, String> headers = new HashMap<>();
        headers.put("Referer", BASE + "/");
        if (!sessionCookie.isEmpty()) headers.put("Cookie", sessionCookie);
        http.setDefaultRequestProperties(headers);

        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(20000, 50000, 1500, 3000).build();

        player = new ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(
                        new DefaultDataSource.Factory(this, http))).build();

        playerView = new PlayerView(this);
        playerView.setPlayer(player);
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);

        speedIndex = 0;
        player.setPlaybackSpeed(speeds[speedIndex]);

        player.addListener(new Player.Listener() {
            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayIcons(isPlaying);
                if (isPlaying) scheduleHideControls();
                else handler.removeCallbacks(hideControlsRunnable);
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_ENDED) {
                    handler.removeCallbacks(hideControlsRunnable);
                    if (playerOverlay != null) {
                        playerOverlay.setVisibility(View.VISIBLE);
                        controlsVisible = true;
                    }
                    if (seekBar != null) seekBar.setProgress(1000);
                    updatePlayIcons(false);
                }
            }
        });

        player.setMediaItem(MediaItem.fromUri(videoUrl));
        player.prepare();
        if (resumePos > 0) {
            player.seekTo(resumePos);
        }
        player.play();
    }

    private void playMovie(JSONObject movie) {
        String path = movie.optString("videoUrl", "");
        if (path.isEmpty()) {
            Toast.makeText(this, "Video unavailable", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = path.startsWith("http") ? path : BASE + path;
        try {
            currentMovie = movie;
            createPlayer(url, getSavedPosition(movie));
            miniMode = false;
            fullscreen = false;
            showPlayerPage();
        } catch (Exception e) {
            Toast.makeText(this, "Could not play video", Toast.LENGTH_LONG).show();
        }
    }

    private void playRecommended(JSONObject movie) {
        if (movie == null) return;
        String path = movie.optString("videoUrl", "");
        if (path.isEmpty()) return;
        String url = path.startsWith("http") ? path : BASE + path;
        try {
            currentMovie = movie;
            long resumePos = getSavedPosition(movie);
            if (player == null) {
                createPlayer(url, resumePos);
            } else {
                speedIndex = 0;
                player.setPlaybackSpeed(speeds[speedIndex]);
                player.setMediaItem(MediaItem.fromUri(url));
                player.prepare();
                if (resumePos > 0) player.seekTo(resumePos);
                player.play();
            }
            miniMode = false;
            fullscreen = false;
            showPlayerPage();
        } catch (Exception e) {
            Toast.makeText(this, "Could not play video", Toast.LENGTH_SHORT).show();
        }
    }

    private void showPlayerPage() {
        if (playerView == null || player == null) return;
        if (mainFrame == null || root == null || content == null) {
            showHome();
            return;
        }

        currentPage = "Player";
        miniMode = false;
        fullscreen = false;
        handler.removeCallbacks(heroSlideRunnable);
        handler.removeCallbacks(hideControlsRunnable);
        handler.removeCallbacks(progressRunnable);

        if (miniContainer != null) {
            mainFrame.removeView(miniContainer);
            miniContainer = null;
        }

        if (mainFrame.getParent() == null) {
            setContentView(mainFrame);
        }

        removePlayerFromParent();
        content.removeAllViews();
        updateNav();

        content.addView(buildEmbeddedPlayerBox(false));

        addSpace(content, 14);
        addRecommendedHeader("Recommended for You");
        addSpace(content, 8);
        addSectionRow(movies);

        addSpace(content, 16);
        content.addView(text("Up Next  •  Recommended Movies", 16, WHITE, true));
        addSpace(content, 8);
        for (int i = 0; i < movies.length(); i++) {
            JSONObject movie = movies.optJSONObject(i);
            if (movie == null) continue;
            if (currentMovie != null && movie.optString("title").equals(currentMovie.optString("title"))) continue;
            content.addView(recommendationCard(movie));
            addSpace(content, 8);
        }

        refreshPlayerSurface();
        handler.post(progressRunnable);
    }

    private FrameLayout buildEmbeddedPlayerBox(boolean isFullscreenBox) {
        removePlayerFromParent();
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);

        if (isFullscreenBox) {
            box.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int portraitWidthPx = Math.min(screenW, screenH) - dp(28);
            int heightPx = Math.round(Math.max(dp(180), portraitWidthPx) * 9f / 16f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, heightPx);
            box.setLayoutParams(lp);
        }

        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        box.addView(playerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        playerOverlay = new FrameLayout(this);
        playerOverlay.setBackgroundColor(0x55000000);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(8), dp(10), dp(6));

        speedBtn = text(speeds[speedIndex] + "x", 12, WHITE, true);
        speedBtn.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable spBg = new GradientDrawable();
        spBg.setColor(0x99000000);
        spBg.setCornerRadius(dp(6));
        speedBtn.setBackground(spBg);
        speedBtn.setOnClickListener(v -> {
            if (player == null) return;
            speedIndex = (speedIndex + 1) % speeds.length;
            float sp = speeds[speedIndex];
            player.setPlaybackSpeed(sp);
            speedBtn.setText(sp + "x");
            scheduleHideControls();
        });
        topBar.addView(speedBtn);

        View topSpacer = new View(this);
        topBar.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1));

        TextView volIcon = text("🔊", 15, WHITE, true);
        topBar.addView(volIcon);

        volumeBar = new SeekBar(this);
        volumeBar.setMax(audioManager != null ? audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 100);
        int currentVol = audioManager != null ? audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) : 80;
        volumeBar.setProgress(currentVol);
        volumeBar.setProgressTintList(ColorStateList.valueOf(RED));
        volumeBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x88FFFFFF));
        volumeBar.setThumbTintList(ColorStateList.valueOf(WHITE));
        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && audioManager != null) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0);
                }
                scheduleHideControls();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { handler.removeCallbacks(hideControlsRunnable); }
            @Override public void onStopTrackingTouch(SeekBar bar) { scheduleHideControls(); }
        });
        topBar.addView(volumeBar, new LinearLayout.LayoutParams(dp(110), dp(28)));

        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        playerOverlay.addView(topBar, topParams);

        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);

        TextView rewBtn = text("-10s", 13, WHITE, true);
        rewBtn.setBackground(circleButtonBg());
        rewBtn.setGravity(Gravity.CENTER);
        rewBtn.setOnClickListener(v -> {
            if (player != null) player.seekTo(Math.max(0L, player.getCurrentPosition() - 10000L));
            scheduleHideControls();
        });
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        centerRow.addView(rewBtn, sideLp);

        addSpace(centerRow, 18);

        centerPlayPauseBtn = new ImageButton(this);
        centerPlayPauseBtn.setBackground(circleButtonBg());
        centerPlayPauseBtn.setColorFilter(WHITE);
        centerPlayPauseBtn.setPadding(dp(14), dp(14), dp(14), dp(14));
        centerPlayPauseBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        updatePlayIcons(player != null && player.isPlaying());
        centerPlayPauseBtn.setOnClickListener(v -> {
            togglePlayPause();
            scheduleHideControls();
        });
        centerRow.addView(centerPlayPauseBtn, new LinearLayout.LayoutParams(dp(58), dp(58)));

        addSpace(centerRow, 18);

        TextView fwdBtn = text("+10s", 13, WHITE, true);
        fwdBtn.setBackground(circleButtonBg());
        fwdBtn.setGravity(Gravity.CENTER);
        fwdBtn.setOnClickListener(v -> {
            if (player != null) {
                long dur = player.getDuration();
                long target = player.getCurrentPosition() + 10000L;
                if (dur > 0 && dur != C.TIME_UNSET) target = Math.min(dur, target);
                player.seekTo(target);
            }
            scheduleHideControls();
        });
        centerRow.addView(fwdBtn, sideLp);

        FrameLayout.LayoutParams centerParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        playerOverlay.addView(centerRow, centerParams);

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(0x99000000);
        bottomBar.setPadding(dp(8), dp(5), dp(8), dp(5));

        miniPlayBtn = new ImageButton(this);
        miniPlayBtn.setBackgroundColor(Color.TRANSPARENT);
        miniPlayBtn.setColorFilter(WHITE);
        updatePlayIcons(player != null && player.isPlaying());
        miniPlayBtn.setOnClickListener(v -> togglePlayPause());
        bottomBar.addView(miniPlayBtn, new LinearLayout.LayoutParams(dp(28), dp(28)));

        currentTimeText = text("00:00", 11, WHITE, true);
        currentTimeText.setPadding(dp(4), 0, 0, 0);
        bottomBar.addView(currentTimeText);

        bottomBar.addView(text(" / ", 11, GREY, false));

        totalTimeText = text("00:00", 11, WHITE, true);
        bottomBar.addView(totalTimeText);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(ColorStateList.valueOf(RED));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        seekBar.setThumbTintList(ColorStateList.valueOf(RED));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && player != null && player.getDuration() > 0 && player.getDuration() != C.TIME_UNSET) {
                    currentTimeText.setText(formatTime(player.getDuration() * progress / 1000L));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                isSeeking = true;
                handler.removeCallbacks(hideControlsRunnable);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (player != null && player.getDuration() > 0 && player.getDuration() != C.TIME_UNSET) {
                    player.seekTo(player.getDuration() * bar.getProgress() / 1000L);
                }
                isSeeking = false;
                scheduleHideControls();
            }
        });
        bottomBar.addView(seekBar, new LinearLayout.LayoutParams(0, dp(28), 1));

        TextView fullBtn = text(isFullscreenBox ? "✕" : "⛶", 17, WHITE, true);
        fullBtn.setPadding(dp(6), 0, dp(4), 0);
        fullBtn.setOnClickListener(v -> {
            if (isFullscreenBox || fullscreen) exitFullscreen();
            else enterFullscreen();
        });
        bottomBar.addView(fullBtn);

        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        playerOverlay.addView(bottomBar, bottomParams);

        box.addView(playerOverlay, new FrameLayout.LayoutParams(-1, -1));

        box.setOnClickListener(v -> {
            if (controlsVisible) {
                playerOverlay.setVisibility(View.GONE);
                controlsVisible = false;
                handler.removeCallbacks(hideControlsRunnable);
            } else {
                playerOverlay.setVisibility(View.VISIBLE);
                controlsVisible = true;
                scheduleHideControls();
            }
        });

        controlsVisible = true;
        playerOverlay.setVisibility(View.VISIBLE);
        scheduleHideControls();
        return box;
    }

    private void enterFullscreen() {
        if (playerView == null || player == null || isTransitioning || fullscreen) return;
        isTransitioning = true;
        previousOrientation = getRequestedOrientation();
        fullscreen = true;
        hideSystemBars(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        showFullscreenPlayer();
        handler.postDelayed(() -> isTransitioning = false, 450);
    }

    private void exitFullscreen() {
        if (isTransitioning || !fullscreen) return;
        isTransitioning = true;
        fullscreen = false;
        hideSystemBars(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        showPlayerPage();
        handler.postDelayed(() -> {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            isTransitioning = false;
        }, 500);
    }

    private void showFullscreenPlayer() {
        if (playerView == null || player == null) return;
        handler.removeCallbacks(progressRunnable);
        FrameLayout fullFrame = new FrameLayout(this);
        fullFrame.setBackgroundColor(Color.BLACK);
        fullFrame.addView(buildEmbeddedPlayerBox(true), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(fullFrame);
        refreshPlayerSurface();
        handler.post(progressRunnable);
    }

    private void refreshPlayerSurface() {
        if (playerView == null || player == null) return;
        if (playerView.getPlayer() != player) {
            playerView.setPlayer(player);
        }
        playerView.requestLayout();
        playerView.invalidate();
    }

    private void hideSystemBars(boolean hide) {
        View decor = getWindow().getDecorView();
        if (hide) {
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            getWindow().setStatusBarColor(BG);
            getWindow().setNavigationBarColor(BG);
        }
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable);
        if (player != null && player.isPlaying()) {
            handler.postDelayed(hideControlsRunnable, 3500);
        }
    }

    private void updatePlayIcons(boolean isPlaying) {
        int icon = isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play;
        if (centerPlayPauseBtn != null) centerPlayPauseBtn.setImageResource(icon);
        if (miniPlayBtn != null) miniPlayBtn.setImageResource(icon);
    }

    private void togglePlayPause() {
        if (player == null) return;
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0L);
            player.play();
            updatePlayIcons(true);
            scheduleHideControls();
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            updatePlayIcons(false);
        } else {
            player.play();
            updatePlayIcons(true);
            scheduleHideControls();
        }
    }

    private String formatTime(long millis) {
        if (millis < 0) millis = 0;
        long seconds = millis / 1000, minutes = seconds / 60, hours = minutes / 60;
        seconds %= 60;
        minutes %= 60;
        if (hours > 0) return String.format("%d:%02d:%02d", hours, minutes, seconds);
        return String.format("%02d:%02d", minutes, seconds);
    }

    private LinearLayout recommendationCard(JSONObject movie) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(5), dp(7), dp(5), dp(7));
        row.setBackground(gradient(CARD, CARD, 10));

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackgroundColor(0xFF292932);
        row.addView(poster, new LinearLayout.LayoutParams(dp(125), dp(85)));

        String url = movie.optString("posterUrl", "");
        if (!url.isEmpty()) loadImage(poster, url);

        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setPadding(dp(12), 0, dp(5), 0);
        TextView title = text(movie.optString("title", "Movie"), 15, WHITE, true);
        title.setMaxLines(2);
        details.addView(title);
        addSpace(details, 5);
        details.addView(text(movie.optString("category", movie.optString("genre", "Movie")), 12, GREY, false));
        row.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(v -> playRecommended(movie));
        return row;
    }

    private void showMiniPlayer() {
        if (player == null || playerView == null || mainFrame == null || miniMode) return;
        if (miniContainer != null) {
            mainFrame.removeView(miniContainer);
            miniContainer = null;
        }
        removePlayerFromParent();
        playerOverlay = null;
        speedBtn = null;
        miniMode = true;

        miniContainer = new FrameLayout(this);
        miniContainer.setBackgroundColor(0xFF121218);
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(dp(190), dp(115), Gravity.BOTTOM | Gravity.END);
        mp.bottomMargin = dp(70);
        mp.rightMargin = dp(12);

        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        miniContainer.addView(playerView, new FrameLayout.LayoutParams(-1, -1));

        TextView closeMini = text("✕", 14, WHITE, true);
        closeMini.setBackgroundColor(0xAA000000);
        closeMini.setPadding(dp(6), dp(2), dp(6), dp(2));
        closeMini.setOnClickListener(v -> {
            releasePlayer();
            if (miniContainer != null && mainFrame != null) {
                mainFrame.removeView(miniContainer);
                miniContainer = null;
            }
            miniMode = false;
        });
        miniContainer.addView(closeMini, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));

        miniContainer.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    miniDownX = event.getRawX();
                    miniDownY = event.getRawY();
                    miniStartX = v.getTranslationX();
                    miniStartY = v.getTranslationY();
                    miniMoved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - miniDownX;
                    float dy = event.getRawY() - miniDownY;
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) miniMoved = true;
                    v.setTranslationX(miniStartX + dx);
                    v.setTranslationY(miniStartY + dy);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!miniMoved) {
                        miniMode = false;
                        showPlayerPage();
                    }
                    return true;
            }
            return false;
        });

        mainFrame.addView(miniContainer, mp);
    }

    private void removePlayerFromParent() {
        if (playerView != null && playerView.getParent() instanceof ViewGroup) {
            ((ViewGroup) playerView.getParent()).removeView(playerView);
        }
    }

    private void releasePlayer() {
        handler.removeCallbacks(progressRunnable);
        handler.removeCallbacks(hideControlsRunnable);
        removePlayerFromParent();
        if (player != null) {
            player.release();
            player = null;
        }
        playerView = null;
        playerOverlay = null;
        speedBtn = null;
    }

    private void showCategories() {
        handler.removeCallbacks(heroSlideRunnable);
        currentPage = "Categories";
        content.removeAllViews();
        updateNav();
        content.addView(text("Categories", 22, WHITE, true));
        addSpace(content, 12);
        for (int i = 0; i < categories.length(); i++) {
            String cat = categories.optString(i);
            Button b = button(cat);
            b.setOnClickListener(v -> {
                JSONArray list = new JSONArray();
                for (int j = 0; j < movies.length(); j++) {
                    JSONObject m = movies.optJSONObject(j);
                    if (m != null && cat.equalsIgnoreCase(m.optString("category", m.optString("genre", "")))) {
                        list.put(m);
                    }
                }
                content.removeAllViews();
                TextView back = text("‹  All Categories", 14, RED, true);
                back.setOnClickListener(x -> showCategories());
                content.addView(back);
                addSpace(content, 8);
                content.addView(text(cat, 21, WHITE, true));
                addSpace(content, 10);
                for (int k = 0; k < list.length(); k++) {
                    content.addView(recommendationCard(list.optJSONObject(k)));
                    addSpace(content, 8);
                }
            });
            content.addView(b);
            addSpace(content, 8);
        }
        showMiniPlayer();
    }

    private void showSearch() {
        handler.removeCallbacks(heroSlideRunnable);
        currentPage = "Search";
        content.removeAllViews();
        updateNav();
        searchInput = edit("Search movies...");
        content.addView(searchInput);
        addSpace(content, 12);
        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        content.addView(results);

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                results.removeAllViews();
                String q = s.toString().trim().toLowerCase();
                for (int i = 0; i < movies.length(); i++) {
                    JSONObject m = movies.optJSONObject(i);
                    if (m == null) continue;
                    String title = m.optString("title", "").toLowerCase();
                    if (q.isEmpty() || title.contains(q)) {
                        results.addView(recommendationCard(m));
                        addSpace(results, 8);
                    }
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        showMiniPlayer();
    }

    private void showProfile() {
        handler.removeCallbacks(heroSlideRunnable);
        currentPage = "Profile";
        content.removeAllViews();
        updateNav();
        content.addView(text("Profile", 23, WHITE, true));
        addSpace(content, 10);
        content.addView(text("Signed in as: " + (username.isEmpty() ? "User" : username), 15, GREY, false));
        addSpace(content, 20);
        Button logout = button("SIGN OUT");
        logout.setOnClickListener(v -> {
            releasePlayer();
            clearSavedLogin();
            showLogin();
        });
        content.addView(logout);
        showMiniPlayer();
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && player != null && player.isPlaying()) {
            inPip = true;
            PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9))
                    .build();
            enterPictureInPictureMode(params);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (player == null || isTransitioning) return;
        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE && !fullscreen) {
            fullscreen = true;
            hideSystemBars(true);
            showFullscreenPlayer();
        } else if (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT && fullscreen) {
            fullscreen = false;
            hideSystemBars(false);
            showPlayerPage();
        }
    }

    @Override
    public void onBackPressed() {
        if (fullscreen) {
            exitFullscreen();
            return;
        }
        if ("Player".equals(currentPage) || "Details".equals(currentPage) || "Categories".equals(currentPage) || "Search".equals(currentPage) || "Profile".equals(currentPage)) {
            showHomePage();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(heroSlideRunnable);
        if (player != null && !inPip) player.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(heroSlideRunnable);
        releasePlayer();
        executor.shutdownNow();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void addSpace(LinearLayout parent, int h) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(1, dp(h)));
    }

    private TextView text(String t, int size, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(size);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private EditText edit(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(GREY);
        et.setTextColor(WHITE);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
        et.setBackground(gradient(0xFF22222D, 0xFF22222D, 10));
        return et;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(WHITE);
        b.setBackground(gradient(RED, RED, 10));
        b.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(46)));
        return b;
    }

    private GradientDrawable gradient(int start, int end, int radiusDp) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{start, end});
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private GradientDrawable circleButtonBg() {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(0x99000000);
        gd.setStroke(dp(1), 0x55FFFFFF);
        return gd;
    }
}
