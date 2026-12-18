
package com.cineflix.movie;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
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

    private final String BASE =
        "https://cineflix-ib2u.onrender.com";

    private String sessionCookie = "";
    private String username = "";

    private LinearLayout root, content, bottomNav;
    private FrameLayout mainFrame, miniContainer;

    private EditText usernameInput, passwordInput, searchInput;
    private TextView messageText;

    private JSONArray movies = new JSONArray();

    private String currentPage = "Home";
    private String currentCategory = "All";

    private ExoPlayer player;
    private PlayerView playerView;
    private JSONObject currentMovie;

    private SeekBar seekBar;
    private TextView currentTimeText, totalTimeText;

    private boolean miniMode = false;
    private boolean fullscreen = false;
    private boolean inPip = false;
    private boolean isSeeking = false;

    private int previousOrientation =
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;

    private final ExecutorService executor =
        Executors.newFixedThreadPool(4);

    private final Handler handler =
        new Handler(Looper.getMainLooper());

    private final int BG = 0xFF08080D;
    private final int CARD = 0xFF171720;
    private final int RED = 0xFFE50914;
    private final int WHITE = Color.WHITE;
    private final int GREY = 0xFFAAAAAA;

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && seekBar != null &&
                currentTimeText != null && totalTimeText != null &&
                !isSeeking) {

                long duration = player.getDuration();
                long position = player.getCurrentPosition();

                if (duration > 0) {
                    int progress = (int) (
                        (position * 1000L) / duration
                    );

                    seekBar.setProgress(
                        Math.max(0, Math.min(1000, progress))
                    );

                    currentTimeText.setText(formatTime(position));
                    totalTimeText.setText(formatTime(duration));
                }
            }

            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        showLoading();

        request("GET", "/api/visitor/status", null, result -> {
            if (result != null) {
                try {
                    JSONObject data = new JSONObject(result);

                    if (data.optBoolean("loggedIn")) {
                        username = data.optString("username");
                        showHome();
                        return;
                    }
                } catch (Exception ignored) {}
            }

            showLogin();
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
                    "Accept", "application/json"
                );

                if (!sessionCookie.isEmpty()) {
                    connection.setRequestProperty(
                        "Cookie", sessionCookie
                    );
                }

                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty(
                        "Content-Type", "application/json"
                    );

                    OutputStream os = connection.getOutputStream();
                    os.write(body.toString().getBytes("UTF-8"));
                    os.close();
                }

                String setCookie =
                    connection.getHeaderField("Set-Cookie");

                if (setCookie != null) {
                    sessionCookie = setCookie.split(";")[0];
                }

                int code = connection.getResponseCode();

                InputStream input =
                    code >= 200 && code < 400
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
                if (connection != null) {
                    connection.disconnect();
                }
            }

            String finalResult = result;

            handler.post(() -> {
                if (callback != null) {
                    callback.done(finalResult);
                }
            });
        });
    }

    // ---------------- LOADING ----------------

    private void showLoading() {
        LinearLayout loading = new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER);
        loading.setBackgroundColor(BG);

        loading.addView(text("CINEFLIX", 34, RED, true));

        ProgressBar progress = new ProgressBar(this);

        LinearLayout.LayoutParams pp =
            new LinearLayout.LayoutParams(dp(45), dp(45));

        pp.topMargin = dp(20);
        loading.addView(progress, pp);

        setContentView(loading);
    }

    // ---------------- LOGIN ----------------

    private void showLogin() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setPadding(dp(28), dp(25), dp(28), dp(25));
        layout.setBackgroundColor(BG);

        layout.addView(text("CINEFLIX", 38, RED, true));
        addSpace(layout, 8);
        layout.addView(text("YOUR MOVIE WORLD", 12, GREY, true));
        addSpace(layout, 45);

        layout.addView(text("Welcome Back", 25, WHITE, true));
        addSpace(layout, 20);

        usernameInput = edit("Username");
        passwordInput = edit("Password");
        passwordInput.setInputType(129);

        layout.addView(usernameInput);
        addSpace(layout, 15);
        layout.addView(passwordInput);
        addSpace(layout, 25);

        Button login = button("SIGN IN");
        layout.addView(login);

        messageText = text("", 13, RED, false);
        layout.addView(messageText);

        login.setOnClickListener(v -> doLogin(login));

        setContentView(layout);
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
                        result == null ? "{}" : result
                    );

                    if (data.optBoolean("success")) {
                        username = data.optString("username", user);
                        showHome();
                    } else {
                        messageText.setText(
                            data.optString("error", "Login failed")
                        );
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

    // ---------------- MAIN APP LAYOUT ----------------

    private void showHome() {
        currentPage = "Home";

        mainFrame = new FrameLayout(this);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // Header stays visible on every normal page.
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(12), dp(18), dp(12));

        header.addView(text("CINEFLIX", 25, RED, true));

        View spacer = new View(this);
        header.addView(spacer,
            new LinearLayout.LayoutParams(0, 1, 1));

        TextView profile = text("●", 23, WHITE, true);
        header.addView(profile);
        profile.setOnClickListener(v -> showProfile());

        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(25));

        scroll.addView(content);

        root.addView(scroll,
            new LinearLayout.LayoutParams(-1, 0, 1));

        // Bottom navigation stays visible on every normal page.
        bottomNav = new LinearLayout(this);
        bottomNav.setGravity(Gravity.CENTER);
        bottomNav.setBackgroundColor(0xFF111116);
        bottomNav.setPadding(0, dp(8), 0, dp(8));

        addNav("⌂", "Home");
        addNav("▦", "Categories");
        addNav("⌕", "Search");
        addNav("●", "Profile");

        root.addView(bottomNav);

        mainFrame.addView(root,
            new FrameLayout.LayoutParams(-1, -1));

        setContentView(mainFrame);

        loadMovies();
    }

    private void addNav(String icon, String name) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);

        int color = currentPage.equals(name) ? RED : GREY;

        item.addView(text(icon, 23, color, true));
        item.addView(text(name, 11, color, true));

        item.setOnClickListener(v -> {
            if (name.equals("Home")) showHomePage();
            if (name.equals("Categories")) showCategories();
            if (name.equals("Search")) showSearch();
            if (name.equals("Profile")) showProfile();
        });

        bottomNav.addView(item,
            new LinearLayout.LayoutParams(0, -2, 1));
    }

    // ---------------- MOVIES ----------------

    private void loadMovies() {
        content.removeAllViews();
        content.addView(text("Loading movies...", 15, GREY, false));

        request("GET", "/api/movies", null, result -> {
            if (content == null) return;

            content.removeAllViews();

            if (result == null) {
                content.addView(text(
                    "Could not load movies", 14, RED, false
                ));
                return;
            }

            try {
                movies = new JSONArray(result);
                showHomePage();
            } catch (Exception e) {
                content.addView(text(
                    "Movie data error", 14, RED, false
                ));
            }
        });
    }

    private void showHomePage() {
        if (content == null) return;

        currentPage = "Home";
        content.removeAllViews();

        content.addView(text(
            "Welcome to CineFlix", 23, WHITE, true
        ));

        addSpace(content, 20);

        addSection("🔥 Trending Now", movies);
        addSpace(content, 25);
        addSection("✨ Latest Movies", movies);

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

            if (movie != null) {
                row.addView(movieCard(movie));
            }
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

        FrameLayout poster = new FrameLayout(this);
        poster.setBackgroundColor(0xFF292932);

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);

        poster.addView(image,
            new FrameLayout.LayoutParams(-1, dp(195)));

        card.addView(poster);

        String url = movie.optString("posterUrl", "");
        if (!url.isEmpty()) loadImage(image, url);

        TextView title = text(
            movie.optString("title", "Movie"),
            14, WHITE, true
        );

        title.setMaxLines(2);
        title.setPadding(dp(9), dp(8), dp(9), dp(3));
        card.addView(title);

        TextView category = text(
            movie.optString(
                "category", movie.optString("genre", "Movie")
            ),
            11, GREY, false
        );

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
                        "Cookie", sessionCookie
                    );
                }

                InputStream input = connection.getInputStream();
                Bitmap bitmap = BitmapFactory.decodeStream(input);
                input.close();

                if (bitmap != null) {
                    handler.post(() -> image.setImageBitmap(bitmap));
                }

            } catch (Exception ignored) {
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    // ---------------- MOVIE DETAILS ----------------

    private void showDetails(JSONObject movie) {
        currentPage = "Details";
        content.removeAllViews();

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
            25, WHITE, true
        ));

        addSpace(content, 10);

        content.addView(text(
            movie.optString(
                "category", movie.optString("genre", "Movie")
            ),
            13, RED, true
        ));

        addSpace(content, 15);

        content.addView(text(
            movie.optString(
                "description", "Enjoy this movie on CineFlix."
            ),
            14, GREY, false
        ));

        addSpace(content, 20);

        Button play = button("▶  PLAY MOVIE");
        content.addView(play);

        play.setOnClickListener(v -> playMovie(movie));

        showMiniPlayer();
    }

    // ---------------- VIDEO PLAYER ----------------

    private void createPlayer(String videoUrl) throws Exception {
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
                .setBufferDurationsMs(20000, 50000, 1500, 3000)
                .build();

        player = new ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(
                new DefaultMediaSourceFactory(
                    new DefaultDataSource.Factory(this, http)
                )
            )
            .build();

        playerView = new PlayerView(this);
        playerView.setPlayer(player);

        // Hide all built-in controls, including Play/Pause.
        playerView.setUseController(false);
        playerView.setShowBuffering(
            PlayerView.SHOW_BUFFERING_ALWAYS
        );

        playerView.setResizeMode(
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        );

        player.setMediaItem(MediaItem.fromUri(videoUrl));
        player.prepare();
        player.play();
    }

    private void playMovie(JSONObject movie) {
        String path = movie.optString("videoUrl", "");

        if (path.isEmpty()) {
            Toast.makeText(
                this, "Video unavailable", Toast.LENGTH_SHORT
            ).show();
            return;
        }

        String url = path.startsWith("http") ? path : BASE + path;

        try {
            currentMovie = movie;
            createPlayer(url);
            miniMode = false;
            showPlayerPage();

        } catch (Exception e) {
            Toast.makeText(
                this, "Could not play video", Toast.LENGTH_LONG
            ).show();
        }
    }

    private void playRecommended(JSONObject movie) {
        if (movie == null) return;

        String path = movie.optString("videoUrl", "");

        if (path.isEmpty()) {
            Toast.makeText(
                this, "Video unavailable", Toast.LENGTH_SHORT
            ).show();
            return;
        }

        String url = path.startsWith("http") ? path : BASE + path;

        try {
            currentMovie = movie;

            if (player == null) {
                createPlayer(url);
            } else {
                player.setMediaItem(MediaItem.fromUri(url));
                player.prepare();
                player.play();
            }

            miniMode = false;
            showPlayerPage();

        } catch (Exception e) {
            Toast.makeText(
                this, "Could not play video", Toast.LENGTH_SHORT
            ).show();
        }
    }

    // ---------------- YOUTUBE STYLE PLAYER PAGE ----------------

    private void showPlayerPage() {
        if (playerView == null || player == null ||
            content == null || mainFrame == null) {
            return;
        }

        currentPage = "Player";
        miniMode = false;
        fullscreen = false;

        if (miniContainer != null) {
            mainFrame.removeView(miniContainer);
            miniContainer = null;
        }

        removePlayerFromParent();
        handler.removeCallbacks(progressRunnable);

        // IMPORTANT: Do not replace the Activity content.
        // Header and bottom navigation remain visible.
        content.removeAllViews();

        FrameLayout videoArea = new FrameLayout(this);
        videoArea.setBackgroundColor(Color.BLACK);

        int screenWidth =
            getResources().getDisplayMetrics().widthPixels;

        int videoWidthDp =
            (int) (screenWidth /
            getResources().getDisplayMetrics().density) - 32;

        int videoHeightDp =
            (int) (videoWidthDp * 9f / 16f);

        playerView.setResizeMode(
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        );

        videoArea.addView(playerView,
            new FrameLayout.LayoutParams(-1, -1));

        Button full = new Button(this);
        full.setText("⛶");
        full.setTextSize(22);
        full.setTextColor(WHITE);
        full.setBackgroundColor(0x99000000);

        FrameLayout.LayoutParams fp =
            new FrameLayout.LayoutParams(
                dp(48), dp(44), Gravity.BOTTOM | Gravity.END
            );

        videoArea.addView(full, fp);
        full.setOnClickListener(v -> enterFullscreen());

        content.addView(videoArea,
            new LinearLayout.LayoutParams(
                -1, dp(videoHeightDp)
            ));

        // Movie title
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(3), dp(13), dp(3), dp(8));

        String title = currentMovie == null
            ? "Now Playing"
            : currentMovie.optString("title", "Now Playing");

        TextView titleView = text(title, 19, WHITE, true);
        titleView.setMaxLines(2);
        info.addView(titleView);

        addSpace(info, 5);

        info.addView(text(
            "CineFlix • Now Playing", 12, GREY, false
        ));

        content.addView(info);

        // Seek bar
        LinearLayout seekLayout = new LinearLayout(this);
        seekLayout.setOrientation(LinearLayout.VERTICAL);
        seekLayout.setPadding(0, dp(4), 0, dp(8));

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);

        seekBar.setProgressTintList(
            android.content.res.ColorStateList.valueOf(RED)
        );

        seekBar.setThumbTintList(
            android.content.res.ColorStateList.valueOf(RED)
        );

        seekLayout.addView(seekBar,
            new LinearLayout.LayoutParams(-1, dp(32)));

        LinearLayout times = new LinearLayout(this);
        times.setGravity(Gravity.CENTER_VERTICAL);

        currentTimeText = text("00:00", 11, GREY, false);
        totalTimeText = text("00:00", 11, GREY, false);

        times.addView(currentTimeText);

        View timeSpacer = new View(this);
        times.addView(timeSpacer,
            new LinearLayout.LayoutParams(0, 1, 1));

        times.addView(totalTimeText);
        seekLayout.addView(times);

        content.addView(seekLayout);

        seekBar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(
                    SeekBar bar, int progress, boolean fromUser) {

                    if (fromUser && player != null) {
                        long duration = player.getDuration();

                        if (duration > 0) {
                            long position =
                                (duration * progress) / 1000L;

                            currentTimeText.setText(
                                formatTime(position)
                            );
                        }
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                    isSeeking = true;
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                    if (player != null) {
                        long duration = player.getDuration();

                        if (duration > 0) {
                            long position =
                                (duration * bar.getProgress()) / 1000L;

                            player.seekTo(position);
                        }
                    }

                    isSeeking = false;
                }
            }
        );

        addSpace(content, 12);

        content.addView(text(
            "Up Next  •  Recommended Movies",
            18, WHITE, true
        ));

        addSpace(content, 10);

        for (int i = 0; i < movies.length(); i++) {
            JSONObject movie = movies.optJSONObject(i);

            if (movie == null) continue;

            if (currentMovie != null &&
                movie.optString("title").equals(
                    currentMovie.optString("title")
                )) {
                continue;
            }

            content.addView(recommendationCard(movie));
            addSpace(content, 8);
        }

        handler.post(progressRunnable);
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
                "%d:%02d:%02d", hours, minutes, seconds
            );
        }

        return String.format("%02d:%02d", minutes, seconds);
    }

    private LinearLayout recommendationCard(JSONObject movie) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(5), dp(7), dp(5), dp(7));
        row.setBackground(gradient(CARD, CARD, 10));

        LinearLayout.LayoutParams rp =
            new LinearLayout.LayoutParams(-1, dp(100));

        rp.bottomMargin = dp(9);
        row.setLayoutParams(rp);

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackgroundColor(0xFF292932);

        row.addView(poster,
            new LinearLayout.LayoutParams(dp(125), dp(85)));

        String url = movie.optString("posterUrl", "");
        if (!url.isEmpty()) loadImage(poster, url);

        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setPadding(dp(12), 0, dp(5), 0);

        TextView title = text(
            movie.optString("title", "Movie"),
            15, WHITE, true
        );

        title.setMaxLines(2);
        details.addView(title);

        addSpace(details, 5);

        details.addView(text(
            movie.optString(
                "category", movie.optString("genre", "Movie")
            ),
            12, GREY, false
        ));

        row.addView(details,
            new LinearLayout.LayoutParams(0, -2, 1));

        row.setOnClickListener(v -> playRecommended(movie));

        return row;
    }

    // ---------------- FULLSCREEN ----------------

    private void enterFullscreen() {
        if (playerView == null || player == null) return;

        previousOrientation = getRequestedOrientation();
        fullscreen = true;

        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        );

        setRequestedOrientation(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        );

        showFullscreenPlayer();
    }

    private void showFullscreenPlayer() {
        removePlayerFromParent();

        FrameLayout fullFrame = new FrameLayout(this);
        fullFrame.setBackgroundColor(Color.BLACK);

        playerView.setResizeMode(
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        );

        fullFrame.addView(playerView,
            new FrameLayout.LayoutParams(-1, -1));

        Button exit = new Button(this);
        exit.setText("⤢");
        exit.setTextColor(WHITE);
        exit.setTextSize(22);
        exit.setBackgroundColor(0x99000000);

        FrameLayout.LayoutParams ep =
            new FrameLayout.LayoutParams(
                dp(55), dp(50), Gravity.TOP | Gravity.END
            );

        fullFrame.addView(exit, ep);
        exit.setOnClickListener(v -> exitFullscreen());

        setContentView(fullFrame);
    }

    private void exitFullscreen() {
        fullscreen = false;

        getWindow().getDecorView().setSystemUiVisibility(0);

        setRequestedOrientation(previousOrientation);

        if (playerView != null) {
            playerView.setResizeMode(
                AspectRatioFrameLayout.RESIZE_MODE_FIT
            );
        }

        if (mainFrame != null) {
            setContentView(mainFrame);
            showPlayerPage();
        }
    }

    private void removePlayerFromParent() {
        if (playerView != null &&
            playerView.getParent() instanceof ViewGroup) {

            ((ViewGroup) playerView.getParent())
                .removeView(playerView);
        }
    }

    // ---------------- MINI PLAYER ----------------

    private void showMiniPlayer() {
        if (player == null || playerView == null ||
            mainFrame == null || fullscreen ||
            currentPage.equals("Player")) {
            return;
        }

        miniMode = true;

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
                dp(38), dp(38), Gravity.TOP | Gravity.END
            );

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
                dp(180), dp(112), Gravity.TOP | Gravity.RIGHT
            );

        mp.topMargin = dp(75);
        mp.rightMargin = dp(10);

        mainFrame.addView(miniContainer, mp);

        makeMiniDraggable(miniContainer, mp);
    }

    private void makeMiniDraggable(
        View view, FrameLayout.LayoutParams params) {

        view.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            float startX, startY;
            boolean moved = false;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startX = view.getX();
                        startY = view.getY();
                        moved = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;

                        if (Math.abs(dx) > dp(6) ||
                            Math.abs(dy) > dp(6)) {
                            moved = true;
                        }

                        if (moved) {
                            float x = startX + dx;
                            float y = startY + dy;

                            int maxX =
                                mainFrame.getWidth() - view.getWidth();

                            int maxY =
                                mainFrame.getHeight() - view.getHeight();

                            x = Math.max(0, Math.min(x, maxX));
                            y = Math.max(0, Math.min(y, maxY));

                            params.gravity =
                                Gravity.TOP | Gravity.LEFT;

                            params.leftMargin = (int) x;
                            params.topMargin = (int) y;
                            params.rightMargin = 0;

                            view.setLayoutParams(params);
                        }

                        return true;

                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            showPlayerPage();
                        }
                        return true;
                }

                return true;
            }
        });
    }

    // ---------------- CATEGORIES ----------------

    private void showCategories() {
        currentPage = "Categories";
        content.removeAllViews();

        content.addView(text(
            "Browse Categories", 23, WHITE, true
        ));

        addSpace(content, 15);

        request("GET", "/api/categories", null, result -> {
            if (!currentPage.equals("Categories")) return;

            content.removeAllViews();

            content.addView(text(
                "Browse Categories", 23, WHITE, true
            ));

            addSpace(content, 15);

            addCategory("All");

            try {
                JSONArray categories = new JSONArray(result);

                for (int i = 0; i < categories.length(); i++) {
                    addCategory(categories.optString(i));
                }
            } catch (Exception ignored) {}

            showMiniPlayer();
        });

        showMiniPlayer();
    }

    private void addCategory(String category) {
        TextView item = text(
            "▦     " + category + "     ›",
            16, WHITE, true
        );

        item.setPadding(dp(15), 0, dp(15), 0);
        item.setBackground(gradient(CARD, CARD, 12));

        LinearLayout.LayoutParams params =
            new LinearLayout.LayoutParams(-1, dp(55));

        params.bottomMargin = dp(10);
        content.addView(item, params);

        item.setOnClickListener(v -> {
            currentCategory = category;
            showCategoryMovies(category);
        });
    }

    private void showCategoryMovies(String category) {
        currentPage = "Categories";
        content.removeAllViews();

        content.addView(text(
            category + " Movies", 22, WHITE, true
        ));

        addSpace(content, 15);

        for (int i = 0; i < movies.length(); i++) {
            JSONObject movie = movies.optJSONObject(i);
            if (movie == null) continue;

            String cat = movie.optString(
                "category", movie.optString("genre", "")
            );

            if (category.equals("All") ||
                cat.equalsIgnoreCase(category)) {

                content.addView(movieCard(movie));
                addSpace(content, 12);
            }
        }

        showMiniPlayer();
    }

    // ---------------- SEARCH ----------------

    private void showSearch() {
        currentPage = "Search";
        content.removeAllViews();

        content.addView(text(
            "Search Movies", 23, WHITE, true
        ));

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
                        "title", ""
                    ).toLowerCase();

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

    // ---------------- PROFILE ----------------

    private void showProfile() {
        currentPage = "Profile";
        content.removeAllViews();

        content.addView(text("My Profile", 24, WHITE, true));
        addSpace(content, 25);

        content.addView(text("●", 55, RED, true));
        addSpace(content, 12);

        content.addView(text(username, 20, WHITE, true));
        addSpace(content, 8);

        content.addView(text(
            "CineFlix Member", 13, GREY, false
        ));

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
                    sessionCookie = "";
                    username = "";

                    showLogin();
                });
        });

        showMiniPlayer();
    }

    // ---------------- PICTURE IN PICTURE ----------------

    @Override
    public void onUserLeaveHint() {
        super.onUserLeaveHint();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            player != null && player.isPlaying() &&
            !fullscreen) {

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
            isInPictureInPictureMode, newConfig
        );

        inPip = isInPictureInPictureMode;

        if (!inPip && player != null &&
            !currentPage.equals("Player") && !fullscreen) {
            showMiniPlayer();
        }
    }

    // ---------------- UI HELPERS ----------------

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
            new int[]{start, end}
        );

        d.setCornerRadius(dp(radius));
        return d;
    }

    private void addSpace(LinearLayout layout, int height) {
        View space = new View(this);

        layout.addView(space,
            new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int dp(int value) {
        return (int) (
            value *
            getResources().getDisplayMetrics().density + 0.5f
        );
    }

    private void releasePlayer() {
        handler.removeCallbacks(progressRunnable);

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
        currentTimeText = null;
        totalTimeText = null;
        miniMode = false;
        isSeeking = false;
    }

    // ---------------- BACK BUTTON ----------------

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

        if (currentPage.equals("Details") ||
            currentPage.equals("Categories") ||
            currentPage.equals("Search") ||
            currentPage.equals("Profile")) {

            showHomePage();
            showMiniPlayer();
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
