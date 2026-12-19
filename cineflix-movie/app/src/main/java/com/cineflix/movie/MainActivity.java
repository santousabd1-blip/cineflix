
package com.cineflix.movie;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;
import android.text.TextWatcher;
import android.text.Editable;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.AspectRatioFrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.io.*;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private final String BASE = "https://cineflix-ib2u.onrender.com";

    private final int BG = 0xFF08090D;
    private final int CARD = 0xFF17191F;
    private final int RED = 0xFFE50914;
    private final int WHITE = Color.WHITE;
    private final int GREY = 0xFFAAAAAA;

    private SharedPreferences prefs;
    private String sessionCookie = "";
    private String username = "";

    private LinearLayout root, content, bottomNav;
    private FrameLayout mainFrame, miniContainer;

    private EditText usernameInput, passwordInput, searchInput;
    private TextView messageText;
    private CheckBox rememberCheck;

    private JSONArray movies = new JSONArray();
    private JSONArray categories = new JSONArray();

    private String currentPage = "Home";

    private ExoPlayer player;
    private PlayerView playerView;
    private JSONObject currentMovie;

    private SeekBar seekBar, volumeBar;
    private TextView currentTimeText, totalTimeText;
    private ImageButton playPauseButton;
    private LinearLayout controlsPanel;

    private boolean fullscreen = false;
    private boolean inPip = false;
    private boolean isSeeking = false;
    private boolean controlsVisible = true;

    private int previousOrientation =
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;

    private final ExecutorService executor =
            Executors.newFixedThreadPool(4);

    private final Handler handler =
            new Handler(Looper.getMainLooper());

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && seekBar != null && !isSeeking) {
                long duration = player.getDuration();
                long position = player.getCurrentPosition();

                if (duration > 0) {
                    seekBar.setProgress(
                            (int) (position * 1000L / duration));

                    currentTimeText.setText(formatTime(position));
                    totalTimeText.setText(formatTime(duration));
                }
            }

            handler.postDelayed(this, 500);
        }
    };

    private final Runnable hideControlsRunnable = () -> {
        if (fullscreen && controlsPanel != null
                && player != null && player.isPlaying()) {
            controlsPanel.setVisibility(View.GONE);
            controlsVisible = false;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        prefs = getSharedPreferences("cineflix_login", MODE_PRIVATE);
        sessionCookie = prefs.getString("cookie", "");
        username = prefs.getString("username", "");

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        showLoading();

        request("GET", "/api/visitor/status", null, result -> {
            try {
                JSONObject data = new JSONObject(
                        result == null ? "{}" : result);

                if (data.optBoolean("loggedIn")) {
                    username = data.optString("username", username);
                    showHome();
                } else {
                    clearSavedLogin();
                    showLogin();
                }
            } catch (Exception e) {
                showLogin();
            }
        });
    }

    private interface ResultCallback {
        void done(String result);
    }

    private void request(String method, String path,
                         JSONObject body, ResultCallback callback) {

        executor.execute(() -> {
            String result = null;
            HttpURLConnection connection = null;

            try {
                connection = (HttpURLConnection)
                        new URL(BASE + path).openConnection();

                connection.setRequestMethod(method);
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty(
                        "Accept", "application/json");

                if (!sessionCookie.isEmpty()) {
                    connection.setRequestProperty(
                            "Cookie", sessionCookie);
                }

                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty(
                            "Content-Type", "application/json");

                    try (OutputStream os =
                                 connection.getOutputStream()) {
                        os.write(body.toString().getBytes("UTF-8"));
                    }
                }

                String setCookie =
                        connection.getHeaderField("Set-Cookie");

                if (setCookie != null) {
                    sessionCookie = setCookie.split(";")[0];
                }

                int code = connection.getResponseCode();

                InputStream input = code >= 200 && code < 400
                        ? connection.getInputStream()
                        : connection.getErrorStream();

                if (input != null) {
                    ByteArrayOutputStream output =
                            new ByteArrayOutputStream();

                    byte[] buffer = new byte[4096];
                    int count;

                    while ((count = input.read(buffer)) != -1) {
                        output.write(buffer, 0, count);
                    }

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
        prefs.edit().clear().apply();
    }

    // LOADING

    private void showLoading() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setBackgroundColor(BG);

        layout.addView(text("CINEFLIX", 36, RED, true));

        ProgressBar progress = new ProgressBar(this);
        LinearLayout.LayoutParams pp =
                new LinearLayout.LayoutParams(dp(45), dp(45));
        pp.topMargin = dp(20);
        layout.addView(progress, pp);

        setContentView(layout);
    }

    // LOGIN

    private void showLogin() {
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

        addSpace(layout, 40);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(24), dp(20), dp(24));
        panel.setBackground(gradient(CARD, CARD, 18));

        panel.addView(text("Welcome Back", 27, WHITE, true));
        addSpace(panel, 7);
        panel.addView(text(
                "Sign in to continue watching", 13, GREY, false));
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
        rememberCheck.setButtonTintList(
                ColorStateList.valueOf(RED));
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
        layout.addView(text(
                "CINEFLIX  •  PREMIUM MOVIE EXPERIENCE",
                10, GREY, true));

        outer.addView(scroll,
                new LinearLayout.LayoutParams(-1, 0, 1));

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
                    JSONObject data = new JSONObject(
                            result == null ? "{}" : result);

                    if (data.optBoolean("success")) {
                        username = data.optString("username", user);

                        if (rememberCheck.isChecked()
                                && !sessionCookie.isEmpty()) {
                            prefs.edit()
                                    .putString("cookie", sessionCookie)
                                    .putString("username", username)
                                    .apply();
                        } else {
                            prefs.edit().clear().apply();
                        }

                        showHome();
                    } else {
                        messageText.setText(
                                data.optString("error", "Login failed"));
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

    // MAIN APP

    private void showHome() {
        currentPage = "Home";

        mainFrame = new FrameLayout(this);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        createHeader();

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(10), dp(16), dp(25));

        scroll.addView(content);

        root.addView(scroll,
                new LinearLayout.LayoutParams(-1, 0, 1));

        bottomNav = new LinearLayout(this);
        bottomNav.setGravity(Gravity.CENTER);
        bottomNav.setBackgroundColor(0xFF101116);
        bottomNav.setPadding(0, dp(7), 0, dp(7));

        root.addView(bottomNav);

        mainFrame.addView(root,
                new FrameLayout.LayoutParams(-1, -1));

        setContentView(mainFrame);

        updateNav();
        loadMovies();
    }

    private void createHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(13), dp(10), dp(13), dp(10));
        header.setBackgroundColor(BG);

        TextView menu = text("☰", 27, WHITE, true);
        menu.setGravity(Gravity.CENTER);
        header.addView(menu,
                new LinearLayout.LayoutParams(dp(43), dp(45)));

        menu.setOnClickListener(v -> showCategories());

        TextView logo = text("CINEFLIX", 25, WHITE, true);
        logo.setTypeface(Typeface.DEFAULT, Typeface.BOLD);

        android.text.SpannableString styled =
                new android.text.SpannableString("CINEFLIX");
        styled.setSpan(
                new android.text.style.ForegroundColorSpan(RED),
                4, 7,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        logo.setText(styled);

        header.addView(logo);

        View spacer = new View(this);
        header.addView(spacer,
                new LinearLayout.LayoutParams(0, 1, 1));

        TextView search = text("⌕", 34, WHITE, true);
        search.setGravity(Gravity.CENTER);
        header.addView(search,
                new LinearLayout.LayoutParams(dp(45), dp(45)));
        search.setOnClickListener(v -> showSearch());

        TextView profile = text("●", 27, RED, true);
        profile.setGravity(Gravity.CENTER);
        header.addView(profile,
                new LinearLayout.LayoutParams(dp(43), dp(45)));
        profile.setOnClickListener(v -> showProfile());

        root.addView(header);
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

        TextView iconView = text(icon, 26, color, true);
        iconView.setGravity(Gravity.CENTER);

        TextView label = text(name, 12, color, true);
        label.setGravity(Gravity.CENTER);

        item.addView(iconView);
        item.addView(label);

        item.setOnClickListener(v -> {
            if (name.equals("Home")) showHomePage();
            if (name.equals("Categories")) showCategories();
            if (name.equals("Search")) showSearch();
            if (name.equals("Profile")) showProfile();
        });

        bottomNav.addView(item,
                new LinearLayout.LayoutParams(0, -2, 1));
    }

    // MOVIES

    private void loadMovies() {
        content.removeAllViews();
        content.addView(text("Loading movies...", 15, GREY, false));

        request("GET", "/api/movies", null, result -> {
            if (content == null) return;

            if (result == null) {
                content.removeAllViews();
                content.addView(text(
                        "Could not load movies", 14, RED, false));
                return;
            }

            try {
                movies = new JSONArray(result);

                request("GET", "/api/categories", null, categoryResult -> {
                    try {
                        categories = new JSONArray(
                                categoryResult == null
                                        ? "[]" : categoryResult);
                    } catch (Exception e) {
                        categories = new JSONArray();
                    }

                    if (currentPage.equals("Home")) showHomePage();
                });

            } catch (Exception e) {
                content.removeAllViews();
                content.addView(text(
                        "Movie data error", 14, RED, false));
            }
        });
    }

    private void showHomePage() {
        if (content == null) return;

        currentPage = "Home";
        content.removeAllViews();
        updateNav();

        content.addView(text(
                "Welcome to CineFlix", 23, WHITE, true));

        addSpace(content, 20);

        addSection("🔥 Trending Now", movies);
        addSpace(content, 22);

        addSection("✨ Latest Movies", movies);
        addSpace(content, 22);

        for (int i = 0; i < categories.length(); i++) {
            String category = categories.optString(i);
            JSONArray filtered = new JSONArray();

            for (int j = 0; j < movies.length(); j++) {
                JSONObject movie = movies.optJSONObject(j);
                if (movie == null) continue;

                String cat = movie.optString(
                        "category", movie.optString("genre", ""));

                if (cat.equalsIgnoreCase(category)) {
                    filtered.put(movie);
                }
            }

            if (filtered.length() > 0) {
                addSection("🎬 " + category, filtered);
                addSpace(content, 22);
            }
        }

        showMiniPlayer();
    }

    private void addSection(String title, JSONArray list) {
        content.addView(text(title, 19, WHITE, true));
        addSpace(content, 10);

        HorizontalScrollView horizontal =
                new HorizontalScrollView(this);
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
        card.setBackground(gradient(CARD, CARD, 12));
        card.setClipToOutline(true);

        LinearLayout.LayoutParams cp =
                new LinearLayout.LayoutParams(dp(145), -2);
        cp.rightMargin = dp(12);

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(0xFF292932);

        card.addView(image,
                new LinearLayout.LayoutParams(-1, dp(195)));

        String url = movie.optString("posterUrl", "");
        if (!url.isEmpty()) loadImage(image, url);

        TextView title = text(
                movie.optString("title", "Movie"),
                14, WHITE, true);
        title.setMaxLines(2);
        title.setPadding(dp(9), dp(8), dp(9), dp(3));
        card.addView(title);

        TextView category = text(
                movie.optString("category",
                        movie.optString("genre", "Movie")),
                11, GREY, false);
        category.setPadding(dp(9), 0, dp(9), dp(10));
        card.addView(category);

        card.setOnClickListener(v -> showDetails(movie));
        card.setLayoutParams(cp);

        return card;
    }

    private void loadImage(ImageView image, String path) {
        String url = path.startsWith("http") ? path : BASE + path;

        executor.execute(() -> {
            HttpURLConnection connection = null;

            try {
                connection = (HttpURLConnection)
                        new URL(url).openConnection();

                connection.setConnectTimeout(12000);
                connection.setReadTimeout(12000);

                if (!sessionCookie.isEmpty()) {
                    connection.setRequestProperty(
                            "Cookie", sessionCookie);
                }

                InputStream input = connection.getInputStream();
                Bitmap bitmap = BitmapFactory.decodeStream(input);
                input.close();

                if (bitmap != null) {
                    handler.post(() -> image.setImageBitmap(bitmap));
                }

            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    // DETAILS

    private void showDetails(JSONObject movie) {
        currentPage = "Details";
        content.removeAllViews();
        updateNav();

        TextView back = text("‹  Back", 17, WHITE, true);
        content.addView(back);
        back.setOnClickListener(v -> showHomePage());

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);

        LinearLayout.LayoutParams pp =
                new LinearLayout.LayoutParams(-1, dp(280));
        pp.topMargin = dp(15);

        content.addView(poster, pp);

        String posterUrl = movie.optString("posterUrl", "");
        if (!posterUrl.isEmpty()) loadImage(poster, posterUrl);

        addSpace(content, 15);

        content.addView(text(
                movie.optString("title", "Movie"),
                25, WHITE, true));

        addSpace(content, 10);

        content.addView(text(
                movie.optString("category",
                        movie.optString("genre", "Movie")),
                13, RED, true));

        addSpace(content, 15);

        content.addView(text(
                movie.optString("description",
                        "Enjoy this movie on CineFlix."),
                14, GREY, false));

        addSpace(content, 20);

        Button play = button("▶  PLAY MOVIE");
        content.addView(play);
        play.setOnClickListener(v -> playMovie(movie));

        showMiniPlayer();
    }

    // VIDEO PLAYER

    private void createPlayer(String videoUrl) {
        releasePlayer();

        DefaultHttpDataSource.Factory http =
                new DefaultHttpDataSource.Factory()
                        .setConnectTimeoutMs(20000)
                        .setReadTimeoutMs(30000)
                        .setAllowCrossProtocolRedirects(true);

        HashMap<String, String> headers = new HashMap<>();
        headers.put("Referer", BASE + "/");

        if (!sessionCookie.isEmpty()) {
            headers.put("Cookie", sessionCookie);
        }

        http.setDefaultRequestProperties(headers);

        DefaultLoadControl loadControl =
                new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(
                                15000, 50000, 1000, 2000)
                        .build();

        player = new ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(
                        new DefaultMediaSourceFactory(
                                new DefaultDataSource.Factory(this, http)))
                .build();

        playerView = new PlayerView(this);
        playerView.setPlayer(player);
        playerView.setUseController(false);
        playerView.setShowBuffering(
                PlayerView.SHOW_BUFFERING_ALWAYS);
        playerView.setResizeMode(
                AspectRatioFrameLayout.RESIZE_MODE_FIT);

        player.setMediaItem(MediaItem.fromUri(videoUrl));
        player.prepare();
        player.play();
    }

    private String videoUrl(JSONObject movie) {
        String path = movie.optString("videoUrl", "");
        if (path.isEmpty()) return "";
        return path.startsWith("http") ? path : BASE + path;
    }

    private void playMovie(JSONObject movie) {
        String url = videoUrl(movie);

        if (url.isEmpty()) {
            Toast.makeText(this, "Video unavailable",
                    Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            currentMovie = movie;
            createPlayer(url);
            showPlayerPage();

        } catch (Exception e) {
            Toast.makeText(this, "Could not play video",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void playRecommended(JSONObject movie) {
        String url = videoUrl(movie);
        if (url.isEmpty()) return;

        currentMovie = movie;

        if (player == null) {
            createPlayer(url);
        } else {
            player.setMediaItem(MediaItem.fromUri(url));
            player.prepare();
            player.play();
        }

        showPlayerPage();
    }

    // SAMPLE-STYLE PLAYER SCREEN

    private void showPlayerPage() {
        if (playerView == null || player == null ||
                content == null || mainFrame == null) return;

        currentPage = "Player";
        fullscreen = false;

        handler.removeCallbacks(hideControlsRunnable);
        handler.removeCallbacks(progressRunnable);

        if (miniContainer != null) {
            mainFrame.removeView(miniContainer);
            miniContainer = null;
        }

        removePlayerFromParent();

        content.removeAllViews();
        updateNav();

        FrameLayout videoArea = new FrameLayout(this);
        videoArea.setBackgroundColor(Color.BLACK);

        int width = getResources()
                .getDisplayMetrics().widthPixels - dp(32);

        int height = (int) (width * 9f / 16f);

        playerView.setResizeMode(
                AspectRatioFrameLayout.RESIZE_MODE_FIT);

        videoArea.addView(playerView,
                new FrameLayout.LayoutParams(-1, -1));

        // Center Play/Pause

        ImageButton centerButton = new ImageButton(this);
        centerButton.setBackground(
                circleBackground(0x99000000));
        centerButton.setColorFilter(WHITE);
        centerButton.setImageResource(
                player.isPlaying()
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play);

        FrameLayout.LayoutParams centerParams =
                new FrameLayout.LayoutParams(
                        dp(68), dp(68), Gravity.CENTER);

        videoArea.addView(centerButton, centerParams);

        centerButton.setOnClickListener(v -> {
            togglePlayPause();
            centerButton.setImageResource(
                    player != null && player.isPlaying()
                            ? android.R.drawable.ic_media_pause
                            : android.R.drawable.ic_media_play);
        });

        // Volume overlay

        LinearLayout volumePanel = new LinearLayout(this);
        volumePanel.setGravity(Gravity.CENTER_VERTICAL);
        volumePanel.setPadding(dp(8), dp(3), dp(10), dp(3));
        volumePanel.setBackground(gradient(
                0xDD111111, 0xDD111111, 12));

        TextView speaker = text("🔊", 18, WHITE, true);
        volumePanel.addView(speaker);

        SeekBar topVolume = new SeekBar(this);
        topVolume.setMax(100);
        topVolume.setProgress(100);
        topVolume.setProgressTintList(
                ColorStateList.valueOf(RED));
        topVolume.setThumbTintList(
                ColorStateList.valueOf(WHITE));

        volumePanel.addView(topVolume,
                new LinearLayout.LayoutParams(dp(110), dp(35)));

        topVolume.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(
                            SeekBar bar, int value, boolean fromUser) {
                        if (fromUser && player != null) {
                            player.setVolume(value / 100f);
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar bar) {}

                    @Override
                    public void onStopTrackingTouch(SeekBar bar) {}
                });

        FrameLayout.LayoutParams vp =
                new FrameLayout.LayoutParams(
                        -2, dp(48), Gravity.TOP | Gravity.END);

        vp.setMargins(0, dp(7), dp(5), 0);
        videoArea.addView(volumePanel, vp);

        // Bottom player controls

        LinearLayout bottomControls = new LinearLayout(this);
        bottomControls.setOrientation(LinearLayout.HORIZONTAL);
        bottomControls.setGravity(Gravity.CENTER_VERTICAL);
        bottomControls.setPadding(
                dp(7), dp(4), dp(7), dp(4));
        bottomControls.setBackgroundColor(0x88000000);

        playPauseButton = new ImageButton(this);
        playPauseButton.setBackgroundColor(Color.TRANSPARENT);
        playPauseButton.setColorFilter(WHITE);
        playPauseButton.setImageResource(
                android.R.drawable.ic_media_pause);

        bottomControls.addView(playPauseButton,
                new LinearLayout.LayoutParams(dp(42), dp(45)));

        playPauseButton.setOnClickListener(v -> togglePlayPause());

        LinearLayout timeBox = new LinearLayout(this);
        timeBox.setGravity(Gravity.CENTER);
        timeBox.setBackground(gradient(
                0xBB111111, 0xBB111111, 8));
        timeBox.setPadding(dp(7), dp(5), dp(7), dp(5));

        currentTimeText = text("00:00", 12, WHITE, true);
        TextView slash = text(" / ", 12, WHITE, false);
        totalTimeText = text("00:00", 12, WHITE, true);

        timeBox.addView(currentTimeText);
        timeBox.addView(slash);
        timeBox.addView(totalTimeText);

        bottomControls.addView(timeBox);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(
                ColorStateList.valueOf(RED));
        seekBar.setThumbTintList(
                ColorStateList.valueOf(RED));

        bottomControls.addView(seekBar,
                new LinearLayout.LayoutParams(0, dp(38), 1));

        ImageButton fullButton = new ImageButton(this);
        fullButton.setBackgroundColor(Color.TRANSPARENT);
        fullButton.setColorFilter(WHITE);
        fullButton.setImageResource(
                android.R.drawable.ic_menu_crop);

        bottomControls.addView(fullButton,
                new LinearLayout.LayoutParams(dp(42), dp(45)));

        fullButton.setOnClickListener(v -> enterFullscreen());

        FrameLayout.LayoutParams bottomParams =
                new FrameLayout.LayoutParams(
                        -1, dp(55), Gravity.BOTTOM);

        videoArea.addView(bottomControls, bottomParams);

        seekBar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {

                    @Override
                    public void onProgressChanged(
                            SeekBar bar, int progress, boolean fromUser) {
                        if (fromUser && player != null) {
                            long duration = player.getDuration();
                            if (duration > 0) {
                                currentTimeText.setText(
                                        formatTime(
                                                duration * progress / 1000L));
                            }
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar bar) {
                        isSeeking = true;
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar bar) {
                        if (player != null &&
                                player.getDuration() > 0) {
                            player.seekTo(
                                    player.getDuration()
                                            * bar.getProgress() / 1000L);
                        }
                        isSeeking = false;
                    }
                });

        content.addView(videoArea,
                new LinearLayout.LayoutParams(-1, dp(height)));

        // Movie title

        addSpace(content, 12);

        String title = currentMovie == null
                ? "Now Playing"
                : currentMovie.optString("title", "Now Playing");

        content.addView(text(title, 19, WHITE, true));
        addSpace(content, 5);
        content.addView(text(
                "CineFlix • Now Playing", 12, GREY, false));

        addSpace(content, 18);

        // Recommended

        LinearLayout recommendationHeader =
                new LinearLayout(this);

        recommendationHeader.setGravity(Gravity.CENTER_VERTICAL);

        recommendationHeader.addView(text(
                "Recommended for You", 19, WHITE, true));

        View spacer = new View(this);
        recommendationHeader.addView(spacer,
                new LinearLayout.LayoutParams(0, 1, 1));

        TextView seeAll = text("See All  ›", 15, RED, true);
        recommendationHeader.addView(seeAll);

        seeAll.setOnClickListener(v -> showHomePage());

        content.addView(recommendationHeader);
        addSpace(content, 12);

        HorizontalScrollView horizontal =
                new HorizontalScrollView(this);

        horizontal.setHorizontalScrollBarEnabled(false);

        LinearLayout recommendedRow = new LinearLayout(this);
        recommendedRow.setOrientation(LinearLayout.HORIZONTAL);

        for (int i = 0; i < movies.length(); i++) {
            JSONObject movie = movies.optJSONObject(i);
            if (movie == null) continue;

            if (currentMovie != null &&
                    movie.optString("title").equals(
                            currentMovie.optString("title"))) {
                continue;
            }

            recommendedRow.addView(movieCard(movie));
        }

        horizontal.addView(recommendedRow);
        content.addView(horizontal);

        player.addListener(new Player.Listener() {
            @Override
            public void onIsPlayingChanged(boolean playing) {
                if (playPauseButton != null) {
                    playPauseButton.setImageResource(
                            playing
                                    ? android.R.drawable.ic_media_pause
                                    : android.R.drawable.ic_media_play);
                }
            }
        });

        handler.post(progressRunnable);
        showMiniPlayer();
    }

    private void togglePlayPause() {
        if (player == null) return;

        if (player.isPlaying()) {
            player.pause();
        } else {
            player.play();
        }

        if (playPauseButton != null) {
            playPauseButton.setImageResource(
                    player.isPlaying()
                            ? android.R.drawable.ic_media_pause
                            : android.R.drawable.ic_media_play);
        }
    }

    private String formatTime(long millis) {
        if (millis < 0) millis = 0;

        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;

        seconds %= 60;
        minutes %= 60;

        if (hours > 0) {
            return String.format(
                    "%d:%02d:%02d", hours, minutes, seconds);
        }

        return String.format("%02d:%02d", minutes, seconds);
    }

    // FULLSCREEN

    private void enterFullscreen() {
        if (playerView == null || player == null) return;

        previousOrientation = getRequestedOrientation();
        fullscreen = true;

        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        setRequestedOrientation(
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);

        showFullscreenPlayer();
    }

    private void showFullscreenPlayer() {
        removePlayerFromParent();

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);

        playerView.setResizeMode(
                AspectRatioFrameLayout.RESIZE_MODE_FIT);

        frame.addView(playerView,
                new FrameLayout.LayoutParams(-1, -1));

        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.BOTTOM);
        overlay.setPadding(dp(18), dp(10), dp(18), dp(20));
        overlay.setBackgroundColor(0x77000000);

        controlsPanel = overlay;

        Button exit = button("✕");
        FrameLayout.LayoutParams exitParams =
                new FrameLayout.LayoutParams(
                        dp(48), dp(48), Gravity.TOP | Gravity.END);

        exitParams.setMargins(0, dp(15), dp(15), 0);
        frame.addView(exit, exitParams);
        exit.setOnClickListener(v -> exitFullscreen());

        addPlayerControls(overlay);

        FrameLayout.LayoutParams overlayParams =
                new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);

        frame.addView(overlay, overlayParams);

        frame.setOnClickListener(v -> toggleFullscreenControls());
        playerView.setOnClickListener(
                v -> toggleFullscreenControls());

        setContentView(frame);

        showFullscreenControls();
    }

    private void addPlayerControls(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);

        playPauseButton = new ImageButton(this);
        playPauseButton.setBackgroundColor(Color.TRANSPARENT);
        playPauseButton.setColorFilter(WHITE);
        playPauseButton.setImageResource(
                player.isPlaying()
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play);

        row.addView(playPauseButton,
                new LinearLayout.LayoutParams(dp(50), dp(45)));

        playPauseButton.setOnClickListener(v -> togglePlayPause());

        currentTimeText = text("00:00", 12, WHITE, true);
        totalTimeText = text("00:00", 12, WHITE, true);

        row.addView(currentTimeText);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(
                ColorStateList.valueOf(RED));
        seekBar.setThumbTintList(
                ColorStateList.valueOf(RED));

        row.addView(seekBar,
                new LinearLayout.LayoutParams(0, dp(38), 1));

        row.addView(totalTimeText);

        parent.addView(row);

        seekBar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(
                            SeekBar bar, int progress, boolean fromUser) {
                        if (fromUser && player != null &&
                                player.getDuration() > 0) {
                            currentTimeText.setText(
                                    formatTime(
                                            player.getDuration()
                                                    * progress / 1000L));
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar bar) {
                        isSeeking = true;
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar bar) {
                        if (player != null &&
                                player.getDuration() > 0) {
                            player.seekTo(
                                    player.getDuration()
                                            * bar.getProgress() / 1000L);
                        }
                        isSeeking = false;
                    }
                });

        controlsPanel = parent;
    }

    private void toggleFullscreenControls() {
        if (!fullscreen || controlsPanel == null) return;

        if (controlsVisible) {
            controlsPanel.setVisibility(View.GONE);
            controlsVisible = false;
            handler.removeCallbacks(hideControlsRunnable);
        } else {
            showFullscreenControls();
        }
    }

    private void showFullscreenControls() {
        if (controlsPanel == null) return;

        controlsPanel.setVisibility(View.VISIBLE);
        controlsVisible = true;

        handler.removeCallbacks(hideControlsRunnable);
        handler.postDelayed(hideControlsRunnable, 5000);
    }

    private void exitFullscreen() {
        fullscreen = false;
        controlsVisible = true;

        handler.removeCallbacks(hideControlsRunnable);

        getWindow().clearFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        getWindow().getDecorView().setSystemUiVisibility(0);

        setRequestedOrientation(previousOrientation);

        if (mainFrame != null) {
            setContentView(mainFrame);
            showPlayerPage();
        }
    }

    // MINI PLAYER

    private void showMiniPlayer() {
        if (player == null || playerView == null ||
                mainFrame == null || fullscreen ||
                currentPage.equals("Player") || inPip) return;

        removePlayerFromParent();

        if (miniContainer != null) {
            mainFrame.removeView(miniContainer);
        }

        miniContainer = new FrameLayout(this);
        miniContainer.setBackground(gradient(CARD, BG, 12));
        miniContainer.setElevation(dp(12));
        miniContainer.setClipToOutline(true);

        miniContainer.addView(playerView,
                new FrameLayout.LayoutParams(-1, -1));

        TextView close = text("✕", 18, WHITE, true);
        close.setGravity(Gravity.CENTER);
        close.setBackgroundColor(0xBB000000);

        FrameLayout.LayoutParams closeParams =
                new FrameLayout.LayoutParams(
                        dp(38), dp(38), Gravity.TOP | Gravity.END);

        miniContainer.addView(close, closeParams);

        close.setOnClickListener(v -> {
            releasePlayer();

            if (miniContainer != null) {
                mainFrame.removeView(miniContainer);
                miniContainer = null;
            }
        });

        FrameLayout.LayoutParams mp =
                new FrameLayout.LayoutParams(
                        dp(180), dp(112), Gravity.TOP | Gravity.RIGHT);

        mp.topMargin = dp(75);
        mp.rightMargin = dp(10);

        mainFrame.addView(miniContainer, mp);

        miniContainer.setOnClickListener(v -> showPlayerPage());
    }

    // CATEGORIES

    private void showCategories() {
        currentPage = "Categories";
        content.removeAllViews();
        updateNav();

        content.addView(text(
                "Browse Categories", 23, WHITE, true));

        addSpace(content, 15);
        addCategory("All");

        for (int i = 0; i < categories.length(); i++) {
            addCategory(categories.optString(i));
        }

        showMiniPlayer();
    }

    private void addCategory(String category) {
        TextView item = text(
                "▦     " + category + "     ›",
                16, WHITE, true);

        item.setPadding(dp(15), 0, dp(15), 0);
        item.setBackground(gradient(CARD, CARD, 12));

        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(-1, dp(55));

        params.bottomMargin = dp(10);

        content.addView(item, params);

        item.setOnClickListener(v -> showCategoryMovies(category));
    }

    private void showCategoryMovies(String category) {
        currentPage = "Categories";
        content.removeAllViews();
        updateNav();

        TextView back = text("‹  Categories", 16, WHITE, true);
        content.addView(back);
        back.setOnClickListener(v -> showCategories());

        addSpace(content, 12);
        content.addView(text(
                category + " Movies", 22, WHITE, true));

        addSpace(content, 15);

        for (int i = 0; i < movies.length(); i++) {
            JSONObject movie = movies.optJSONObject(i);
            if (movie == null) continue;

            String cat = movie.optString(
                    "category", movie.optString("genre", ""));

            if (category.equals("All") ||
                    cat.equalsIgnoreCase(category)) {
                content.addView(movieCard(movie));
                addSpace(content, 12);
            }
        }

        showMiniPlayer();
    }

    // SEARCH

    private void showSearch() {
        currentPage = "Search";
        content.removeAllViews();
        updateNav();

        content.addView(text(
                "Search Movies", 23, WHITE, true));

        searchInput = edit("Search movie title...");

        LinearLayout.LayoutParams ep =
                new LinearLayout.LayoutParams(-1, dp(52));

        ep.topMargin = dp(15);
        content.addView(searchInput, ep);

        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        content.addView(results);

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(
                    CharSequence s, int st, int c, int a) {}

            @Override
            public void onTextChanged(
                    CharSequence s, int start, int before, int count) {

                results.removeAllViews();

                String query = s.toString().toLowerCase().trim();

                for (int i = 0; i < movies.length(); i++) {
                    JSONObject movie = movies.optJSONObject(i);
                    if (movie == null) continue;

                    String title = movie.optString(
                            "title", "").toLowerCase();

                    if (title.contains(query)) {
                        results.addView(movieCard(movie));
                        addSpace(results, 10);
                    }
                }
            }

            @Override
            public void afterTextChanged(Editable e) {}
        });

        showMiniPlayer();
    }

    // PROFILE

    private void showProfile() {
        currentPage = "Profile";
        content.removeAllViews();
        updateNav();

        content.addView(text("My Profile", 24, WHITE, true));
        addSpace(content, 25);

        content.addView(text("●", 55, RED, true));
        addSpace(content, 12);

        content.addView(text(username, 20, WHITE, true));
        addSpace(content, 8);

        content.addView(text(
                "CineFlix Member", 13, GREY, false));

        addSpace(content, 30);

        Button logout = button("LOG OUT");
        content.addView(logout);

        logout.setOnClickListener(v -> {
            request("POST", "/api/visitor/logout",
                    new JSONObject(), result -> {

                releasePlayer();

                if (miniContainer != null && mainFrame != null) {
                    mainFrame.removeView(miniContainer);
                }

                miniContainer = null;
                clearSavedLogin();
                showLogin();
            });
        });

        showMiniPlayer();
    }

    // PICTURE IN PICTURE

    @Override
    public void onUserLeaveHint() {
        super.onUserLeaveHint();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                player != null && player.isPlaying() && !fullscreen) {

            try {
                PictureInPictureParams params =
                        new PictureInPictureParams.Builder()
                                .setAspectRatio(new Rational(16, 9))
                                .build();

                enterPictureInPictureMode(params);

            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onPictureInPictureModeChanged(
            boolean isInPictureInPictureMode,
            Configuration newConfig) {

        super.onPictureInPictureModeChanged(
                isInPictureInPictureMode, newConfig);

        inPip = isInPictureInPictureMode;

        if (root != null) {
            root.setVisibility(inPip ? View.GONE : View.VISIBLE);
        }

        if (!inPip && player != null &&
                !currentPage.equals("Player") && !fullscreen) {
            showMiniPlayer();
        }
    }

    // UI HELPERS

    private TextView text(String value, int size,
                          int color, boolean bold) {

        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);

        if (bold) {
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }

        return t;
    }

    private EditText edit(String hint) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextColor(WHITE);
        e.setHintTextColor(GREY);
        e.setHint(hint);
        e.setPadding(dp(15), 0, dp(15), 0);
        e.setBackground(gradient(CARD, CARD, 10));
        return e;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(WHITE);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setAllCaps(false);
        b.setBackground(gradient(RED, RED, 10));
        return b;
    }

    private GradientDrawable gradient(
            int start, int end, int radius) {

        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{start, end});

        d.setCornerRadius(dp(radius));
        return d;
    }

    private GradientDrawable circleBackground(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private void addSpace(LinearLayout layout, int height) {
        View space = new View(this);

        layout.addView(space,
                new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int dp(int value) {
        return (int) (value *
                getResources().getDisplayMetrics().density + 0.5f);
    }

    private void removePlayerFromParent() {
        if (playerView != null &&
                playerView.getParent() instanceof ViewGroup) {
            ((ViewGroup) playerView.getParent())
                    .removeView(playerView);
        }
    }

    private void releasePlayer() {
        handler.removeCallbacks(progressRunnable);
        handler.removeCallbacks(hideControlsRunnable);

        if (playerView != null) {
            removePlayerFromParent();
            playerView.setPlayer(null);
            playerView = null;
        }

        if (player != null) {
            player.release();
            player = null;
        }

        seekBar = null;
        volumeBar = null;
        playPauseButton = null;
        currentTimeText = null;
        totalTimeText = null;
        controlsPanel = null;

        isSeeking = false;
    }

    // BACK BUTTON

    @Override
    public void onBackPressed() {
        if (fullscreen) {
            exitFullscreen();
            return;
        }

        if (currentPage.equals("Player")) {
            showHomePage();
            showMiniPlayer();
            return;
        }

        if (currentPage.equals("Details")) {
            showHomePage();
            return;
        }

        if (currentPage.equals("Categories") ||
                currentPage.equals("Search") ||
                currentPage.equals("Profile")) {
            showHomePage();
            return;
        }

        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        executor.shutdownNow();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
