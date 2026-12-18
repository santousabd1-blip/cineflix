
package com.cineflix.movie;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import android.text.TextWatcher;
import android.text.Editable;

import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.io.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private final String BASE =
        "https://cineflix-ib2u.onrender.com";

    private String sessionCookie = "";
    private String username = "";

    private LinearLayout root;
    private LinearLayout content;
    private LinearLayout bottomNav;
    private FrameLayout mainFrame;

    private EditText searchInput;
    private EditText usernameInput;
    private EditText passwordInput;

    private TextView pageTitle;
    private TextView messageText;

    private JSONArray movies = new JSONArray();
    private JSONArray filteredMovies = new JSONArray();

    private String currentCategory = "All";
    private String currentPage = "Home";

    private ExoPlayer player;
    private PlayerView playerView;
    private FrameLayout playerScreen;

    private final ExecutorService executor =
        Executors.newFixedThreadPool(4);

    private final Handler handler =
        new Handler(Looper.getMainLooper());

    private final int BG = 0xFF08080D;
    private final int CARD = 0xFF171720;
    private final int RED = 0xFFE50914;
    private final int WHITE = Color.WHITE;
    private final int GREY = 0xFFAAAAAA;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        showLoading();

        request("GET", "/api/visitor/status", null,
            result -> {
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

    private void request(
        String method,
        String path,
        JSONObject body,
        ResultCallback callback
    ) {
        executor.execute(() -> {
            String result = null;
            HttpURLConnection connection = null;

            try {
                URL url = new URL(BASE + path);
                connection =
                    (HttpURLConnection) url.openConnection();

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

                    OutputStream os =
                        connection.getOutputStream();

                    os.write(body.toString().getBytes("UTF-8"));
                    os.close();
                }

                String setCookie =
                    connection.getHeaderField("Set-Cookie");

                if (setCookie != null) {
                    String[] parts = setCookie.split(";");

                    if (parts.length > 0) {
                        sessionCookie = parts[0];
                    }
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

            } catch (Exception e) {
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

    private void showLoading() {
        root = new LinearLayout(this);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(BG);
        root.setOrientation(LinearLayout.VERTICAL);

        TextView logo = text("CINEFLIX", 34, RED, true);
        root.addView(logo);

        ProgressBar progress = new ProgressBar(this);
        LinearLayout.LayoutParams pp =
            new LinearLayout.LayoutParams(
                dp(45), dp(45));
        pp.topMargin = dp(25);
        root.addView(progress, pp);

        setContentView(root);
    }

    private void showLogin() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(28), dp(25), dp(28), dp(25));
        root.setBackgroundColor(BG);

        TextView logo = text("CINEFLIX", 38, RED, true);
        root.addView(logo);

        TextView subtitle =
            text("YOUR MOVIE WORLD", 12, GREY, true);

        LinearLayout.LayoutParams sp =
            new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(8);
        root.addView(subtitle, sp);

        TextView heading =
            text("Welcome Back", 25, WHITE, true);

        LinearLayout.LayoutParams hp =
            new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = dp(55);
        root.addView(heading, hp);

        TextView desc =
            text("Sign in to continue watching", 14, GREY, false);

        LinearLayout.LayoutParams dp1 =
            new LinearLayout.LayoutParams(-1, -2);
        dp1.topMargin = dp(8);
        root.addView(desc, dp1);

        usernameInput = edit("Username");
        passwordInput = edit("Password");
        passwordInput.setInputType(129);

        addSpace(root, 35);
        root.addView(usernameInput);
        addSpace(root, 15);
        root.addView(passwordInput);
        addSpace(root, 25);

        Button login = button("SIGN IN");
        root.addView(login);

        messageText = text("", 13, RED, false);

        LinearLayout.LayoutParams mp =
            new LinearLayout.LayoutParams(-1, -2);
        mp.topMargin = dp(15);
        root.addView(messageText, mp);

        TextView note = text(
            "Account provided by CineFlix Admin",
            12, GREY, false);

        LinearLayout.LayoutParams np =
            new LinearLayout.LayoutParams(-1, -2);
        np.topMargin = dp(35);
        root.addView(note, np);

        login.setOnClickListener(v -> doLogin(login));
        setContentView(root);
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

            request("POST", "/api/visitor/login", body,
                result -> {
                    login.setEnabled(true);
                    login.setText("SIGN IN");

                    try {
                        JSONObject data =
                            new JSONObject(result == null
                                ? "{}" : result);

                        if (data.optBoolean("success")) {
                            username =
                                data.optString("username", user);
                            showHome();
                        } else {
                            messageText.setText(
                                data.optString(
                                    "error", "Login failed"));
                        }
                    } catch (Exception e) {
                        messageText.setText(
                            "Connection failed. Try again.");
                    }
                });

        } catch (Exception e) {
            login.setEnabled(true);
            login.setText("SIGN IN");
            messageText.setText("Something went wrong");
        }
    }

    private void showHome() {
        currentPage = "Home";

        mainFrame = new FrameLayout(this);
        mainFrame.setBackgroundColor(BG);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(12), dp(18), dp(12));

        TextView logo = text("CINEFLIX", 25, RED, true);
        header.addView(logo);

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
        content.setPadding(dp(16), dp(5), dp(16), dp(25));

        scroll.addView(content);
        root.addView(scroll,
            new LinearLayout.LayoutParams(-1, 0, 1));

        bottomNav = new LinearLayout(this);
        bottomNav.setGravity(Gravity.CENTER);
        bottomNav.setBackgroundColor(0xFF111116);
        bottomNav.setPadding(0, dp(9), 0, dp(9));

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

        TextView symbol = text(icon, 23, WHITE, true);
        TextView label = text(name, 11, GREY, false);

        item.addView(symbol);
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

    private void loadMovies() {
        content.removeAllViews();

        TextView loading = text(
            "Loading movies...", 15, GREY, false);
        content.addView(loading);

        request("GET", "/api/movies", null,
            result -> {
                content.removeAllViews();

                if (result == null) {
                    content.addView(text(
                        "Could not load movies. Check connection.",
                        14, RED, false));
                    return;
                }

                try {
                    movies = new JSONArray(result);
                    filteredMovies = movies;
                    showHomePage();
                } catch (Exception e) {
                    content.addView(text(
                        "Movie data error", 14, RED, false));
                }
            });
    }

    private void showHomePage() {
        currentPage = "Home";
        content.removeAllViews();

        TextView banner = text(
            "STREAM YOUR FAVOURITE MOVIES",
            23, WHITE, true);

        banner.setPadding(dp(16), dp(35), dp(16), dp(35));
        banner.setGravity(Gravity.CENTER);
        banner.setBackground(gradient(RED, 0xFF26050A, 18));

        content.addView(banner);

        addSpace(content, 22);

        addSection("Trending Now", movies);

        addSpace(content, 20);

        addSection("Latest Movies", movies);
    }

    private void addSection(String title, JSONArray list) {
        TextView heading = text(title, 20, WHITE, true);

        LinearLayout.LayoutParams hp =
            new LinearLayout.LayoutParams(-1, -2);
        hp.bottomMargin = dp(12);
        content.addView(heading, hp);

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

        String posterUrl = movie.optString("posterUrl", "");

        if (!posterUrl.isEmpty()) {
            loadImage(image, posterUrl);
        }

        TextView title = text(
            movie.optString("title", "Movie"),
            14, WHITE, true);

        title.setMaxLines(2);
        title.setPadding(dp(9), dp(9), dp(9), dp(3));
        card.addView(title);

        TextView category = text(
            movie.optString(
                "category",
                movie.optString("genre", "Movie")),
            11, GREY, false);

        category.setPadding(dp(9), 0, dp(9), dp(10));
        card.addView(category);

        card.setOnClickListener(v -> showDetails(movie));

        card.setLayoutParams(cp);
        return card;
    }

    private void loadImage(ImageView image, String path) {
        String imageUrl = path.startsWith("http")
            ? path : BASE + path;

        executor.execute(() -> {
            try {
                HttpURLConnection connection =
                    (HttpURLConnection)
                    new URL(imageUrl).openConnection();

                connection.setConnectTimeout(12000);
                connection.setReadTimeout(12000);

                if (!sessionCookie.isEmpty()) {
                    connection.setRequestProperty(
                        "Cookie", sessionCookie);
                }

                InputStream input =
                    connection.getInputStream();

                Bitmap bitmap =
                    BitmapFactory.decodeStream(input);

                input.close();
                connection.disconnect();

                if (bitmap != null) {
                    handler.post(() ->
                        image.setImageBitmap(bitmap));
                }
            } catch (Exception ignored) {}
        });
    }

    private void showDetails(JSONObject movie) {
        currentPage = "Details";
        content.removeAllViews();

        TextView back = text("‹  Back", 17, WHITE, true);
        content.addView(back);
        back.setOnClickListener(v -> showHomePage());

        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackgroundColor(CARD);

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

        addSpace(content, 8);

        content.addView(text(
            movie.optString(
                "category",
                movie.optString("genre", "")),
            13, RED, true));

        addSpace(content, 15);

        content.addView(text(
            movie.optString("description",
                "Enjoy this movie on CineFlix."),
            14, GREY, false));

        addSpace(content, 25);

        Button play = button("▶  PLAY MOVIE");
        content.addView(play);

        play.setOnClickListener(v -> {
            String video = movie.optString("videoUrl", "");

            if (video.isEmpty()) {
                Toast.makeText(this,
                    "Video unavailable", Toast.LENGTH_SHORT).show();
                return;
            }

            playMovie(video);
        });
    }

    private void showCategories() {
        currentPage = "Categories";
        content.removeAllViews();

        content.addView(text(
            "Browse Categories", 23, WHITE, true));

        addSpace(content, 18);

        request("GET", "/api/categories", null,
            result -> {
                if (result == null) return;

                content.removeAllViews();
                content.addView(text(
                    "Browse Categories", 23, WHITE, true));

                try {
                    JSONArray categories = new JSONArray(result);

                    addCategory("All");

                    for (int i = 0; i < categories.length(); i++) {
                        addCategory(categories.optString(i));
                    }

                } catch (Exception ignored) {
                    addCategory("All");
                }
            });
    }

    private void addCategory(String category) {
        Button item = button(category);
        LinearLayout.LayoutParams params =
            new LinearLayout.LayoutParams(-1, dp(48));
        params.bottomMargin = dp(10);

        content.addView(item, params);

        item.setOnClickListener(v -> {
            currentCategory = category;
            showCategoryMovies(category);
        });
    }

    private void showCategoryMovies(String category) {
        content.removeAllViews();

        TextView heading = text(
            category + " Movies", 22, WHITE, true);
        content.addView(heading);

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
    }

    private void showSearch() {
        currentPage = "Search";
        content.removeAllViews();

        content.addView(text(
            "Search Movies", 23, WHITE, true));

        searchInput = edit("Search movie title...");

        LinearLayout.LayoutParams ep =
            new LinearLayout.LayoutParams(-1, dp(52));
        ep.topMargin = dp(18);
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
    }

    private void showProfile() {
        currentPage = "Profile";
        content.removeAllViews();

        content.addView(text(
            "My Profile", 24, WHITE, true));

        addSpace(content, 30);

        content.addView(text(
            "●", 55, RED, true));

        addSpace(content, 12);

        content.addView(text(
            username, 20, WHITE, true));

        addSpace(content, 8);

        content.addView(text(
            "CineFlix Member", 13, GREY, false));

        addSpace(content, 35);

        Button logout = button("LOG OUT");
        content.addView(logout);

        logout.setOnClickListener(v -> {
            request("POST", "/api/visitor/logout",
                new JSONObject(), result -> {
                    sessionCookie = "";
                    username = "";
                    releasePlayer();
                    showLogin();
                });
        });
    }

    private void playMovie(String path) {
        String videoUrl = path.startsWith("http")
            ? path : BASE + path;

        try {
            releasePlayer();

            DefaultHttpDataSource.Factory http =
                new DefaultHttpDataSource.Factory()
                    .setConnectTimeoutMs(20000)
                    .setReadTimeoutMs(30000)
                    .setAllowCrossProtocolRedirects(true);

            http.setDefaultRequestProperties(
                new java.util.HashMap<String, String>() {{
                    put("Referer", BASE + "/");
                    if (!sessionCookie.isEmpty()) {
                        put("Cookie", sessionCookie);
                    }
                }}
            );

            DefaultLoadControl loadControl =
                new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        20000, 50000, 1500, 3000)
                    .build();

            player = new ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(
                    new DefaultMediaSourceFactory(
                        new DefaultDataSource.Factory(this, http)))
                .build();

            playerScreen = new FrameLayout(this);
            playerScreen.setBackgroundColor(Color.BLACK);

            playerView = new PlayerView(this);
            playerView.setPlayer(player);
            playerView.setUseController(true);
            playerView.setShowBuffering(
                PlayerView.SHOW_BUFFERING_ALWAYS);

            playerScreen.addView(playerView,
                new FrameLayout.LayoutParams(-1, -1));

            TextView close = text("✕", 24, WHITE, true);
            close.setGravity(Gravity.CENTER);
            close.setBackgroundColor(0x99000000);

            FrameLayout.LayoutParams closeParams =
                new FrameLayout.LayoutParams(
                    dp(50), dp(50), Gravity.TOP | Gravity.START);

            playerScreen.addView(close, closeParams);
            close.setOnClickListener(v -> {
                releasePlayer();
                setContentView(mainFrame);
            });

            setContentView(playerScreen);

            MediaItem item = MediaItem.fromUri(videoUrl);
            player.setMediaItem(item);
            player.prepare();
            player.play();

        } catch (Exception e) {
            Toast.makeText(this,
                "Could not play video", Toast.LENGTH_LONG).show();
        }
    }

    private void releasePlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private TextView text(
        String value, int size, int color, boolean bold
    ) {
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
        int start, int end, int radius
    ) {
        GradientDrawable d =
            new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{start, end});

        d.setCornerRadius(dp(radius));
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

    @Override
    public void onBackPressed() {
        if (player != null) {
            releasePlayer();
            if (mainFrame != null) setContentView(mainFrame);
        } else if (!currentPage.equals("Home")) {
            showHomePage();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        executor.shutdownNow();
        super.onDestroy();
    }
}
