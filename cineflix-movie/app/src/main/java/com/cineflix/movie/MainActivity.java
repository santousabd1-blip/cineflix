package com.cineflix.movie;
package com.cineflix.movie;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.view.View;
import android.view.Gravity;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebSettings;
import android.webkit.WebChromeClient;
import android.webkit.CookieManager;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.LinearLayout;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.ui.PlayerView;

import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {

    private WebView webView;
    private ProgressBar progressBar;
    private FrameLayout rootLayout;
    private FrameLayout playerContainer;
    private FrameLayout introContainer;
    private PlayerView playerView;
    private ExoPlayer player;

    private final String SITE_URL =
        "https://cineflix-ib2u.onrender.com/";

    private final String SITE_HOST =
        "cineflix-ib2u.onrender.com";

    private final Handler handler =
        new Handler(Looper.getMainLooper());

    private boolean introShowing = false;
    private int slideIndex = 0;
    private String homeUrl = SITE_URL;

    private final String[] slideTitles = {
        "WELCOME TO CINEFLIX",
        "YOUR MOVIE WORLD",
        "UNLIMITED ENTERTAINMENT"
    };

    private final String[] slideSubtitles = {
        "Your next cinematic experience starts here.",
        "Discover movies. Enjoy every moment.",
        "Sit back, relax and enjoy the show."
    };

    private final int[] slideColors = {
        0xFF5A0710,
        0xFF15152E,
        0xFF35100D
    };

    private TextView slideTitle;
    private TextView slideSubtitle;
    private TextView slideCounter;
    private LinearLayout dotsLayout;

    private final Runnable slideRunnable = new Runnable() {
        @Override
        public void run() {
            slideIndex++;

            if (slideIndex >= slideTitles.length) {
                finishSlideshow();
                return;
            }

            showSlide(slideIndex);
            handler.postDelayed(this, 1600);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        webView = new WebView(this);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        
        webView.addJavascriptInterface(
            new CineFlixBridge(),
              "CineFlixNative"
);

        webView.setBackgroundColor(Color.BLACK);

        webView.setWebViewClient(new WebViewClient() {

            @Override
            public boolean shouldOverrideUrlLoading(
                WebView view,
                android.webkit.WebResourceRequest request
            ) {
                Uri uri = request.getUrl();

                if ("https".equals(uri.getScheme())
                    && SITE_HOST.equals(uri.getHost())) {

                    String path = uri.getPath();

                    boolean isHome =
                        path == null || path.equals("/")
                        || path.equals("/index.html");

                    String cookies = CookieManager
                        .getInstance()
                        .getCookie(SITE_URL);

                    boolean hasVisitorSession =
                        cookies != null
                        && cookies.contains("connect.sid=");

                    if (isHome && hasVisitorSession
                        && !introShowing) {
                        homeUrl = uri.toString();
                        startSlideshow();
                        return true;
                    }

                    return false;
                }

                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(
                WebView view,
                int progress
            ) {
                if (progressBar != null) {
                    progressBar.setVisibility(
                        progress == 100 ? View.GONE : View.VISIBLE
                    );
                }
            }
        });

        rootLayout.addView(
            webView,
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        );

        progressBar = new ProgressBar(this);

        FrameLayout.LayoutParams progressParams =
            new FrameLayout.LayoutParams(
                80, 80, Gravity.CENTER
            );

        rootLayout.addView(progressBar, progressParams);

        createSlideshow();
        createPlayerView();

        setContentView(rootLayout);

        webView.loadUrl(SITE_URL + "visitor-login.html");
    }

    private void createSlideshow() {

        introContainer = new FrameLayout(this);
        introContainer.setVisibility(View.GONE);
        introContainer.setBackgroundColor(Color.BLACK);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(28, 30, 28, 30);

        FrameLayout.LayoutParams contentParams =
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            );

        introContainer.addView(content, contentParams);

        TextView logo = new TextView(this);
        logo.setText("CINEFLIX");
        logo.setTextColor(0xFFE50914);
        logo.setTextSize(34);
        logo.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        logo.setLetterSpacing(0.12f);
        logo.setGravity(Gravity.CENTER);

        content.addView(logo);

        TextView tagline = new TextView(this);
        tagline.setText("MOVIES  •  ENTERTAINMENT");
        tagline.setTextColor(0xFFAAAAAA);
        tagline.setTextSize(10);
        tagline.setLetterSpacing(0.22f);
        tagline.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams taglineParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );

        taglineParams.topMargin = 10;
        content.addView(tagline, taglineParams);

        slideTitle = new TextView(this);
        slideTitle.setTextColor(Color.WHITE);
        slideTitle.setTextSize(27);
        slideTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        slideTitle.setGravity(Gravity.CENTER);
        slideTitle.setShadowLayer(22, 0, 0, 0xFFE50914);

        LinearLayout.LayoutParams titleParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );

        titleParams.topMargin = 65;
        content.addView(slideTitle, titleParams);

        slideSubtitle = new TextView(this);
        slideSubtitle.setTextColor(0xFFCCCCCC);
        slideSubtitle.setTextSize(14);
        slideSubtitle.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams subtitleParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );

        subtitleParams.topMargin = 18;
        content.addView(slideSubtitle, subtitleParams);

        dotsLayout = new LinearLayout(this);
        dotsLayout.setGravity(Gravity.CENTER);
        dotsLayout.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout.LayoutParams dotsParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );

        dotsParams.topMargin = 55;
        content.addView(dotsLayout, dotsParams);

        slideCounter = new TextView(this);
        slideCounter.setTextColor(0xFF888888);
        slideCounter.setTextSize(11);
        slideCounter.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams counterParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );

        counterParams.topMargin = 25;
        content.addView(slideCounter, counterParams);

        rootLayout.addView(
            introContainer,
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        );
    }

    private void startSlideshow() {
        if (introShowing) return;

        introShowing = true;
        slideIndex = 0;

        if (progressBar != null) {
            progressBar.setVisibility(View.GONE);
        }

        introContainer.setVisibility(View.VISIBLE);
        introContainer.setAlpha(0f);
        introContainer.animate()
            .alpha(1f)
            .setDuration(450)
            .start();

        showSlide(0);
        handler.removeCallbacks(slideRunnable);
        handler.postDelayed(slideRunnable, 1600);
    }

    private void showSlide(int index) {

        GradientDrawable background =
            new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] {
                    slideColors[index],
                    0xFF080808,
                    0xFF050505
                }
            );

        introContainer.setBackground(background);

        slideTitle.animate()
            .alpha(0f)
            .translationY(25)
            .setDuration(180)
            .withEndAction(() -> {
                slideTitle.setText(slideTitles[index]);
                slideSubtitle.setText(slideSubtitles[index]);

                slideTitle.setTranslationY(-20);
                slideTitle.animate()
                    .alpha(1f)
                    .translationY(0)
                    .setDuration(450)
                    .setInterpolator(
                        new AccelerateDecelerateInterpolator()
                    )
                    .start();

                slideSubtitle.setAlpha(0f);
                slideSubtitle.animate()
                    .alpha(1f)
                    .setDuration(550)
                    .start();
            })
            .start();

        slideCounter.setText(
            "0" + (index + 1) + "  /  0" + slideTitles.length
        );

        dotsLayout.removeAllViews();

        for (int i = 0; i < slideTitles.length; i++) {
            TextView dot = new TextView(this);
            dot.setText("●");
            dot.setTextSize(12);
            dot.setTextColor(
                i == index ? 0xFFE50914 : 0xFF555555
            );

            LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                );

            params.setMargins(9, 0, 9, 0);
            dotsLayout.addView(dot, params);
        }
    }

    private void finishSlideshow() {

        handler.removeCallbacks(slideRunnable);

        introContainer.animate()
            .alpha(0f)
            .setDuration(400)
            .withEndAction(() -> {
                introContainer.setVisibility(View.GONE);
                introContainer.setAlpha(1f);
                introShowing = false;

                webView.loadUrl(homeUrl);
            })
            .start();
    }

    private void createPlayerView() {

        playerContainer = new FrameLayout(this);
        playerContainer.setBackgroundColor(Color.BLACK);
        playerContainer.setVisibility(View.GONE);

        playerView = new PlayerView(this);
        playerView.setUseController(true);
        playerView.setShowBuffering(
            PlayerView.SHOW_BUFFERING_ALWAYS
        );

        playerContainer.addView(
            playerView,
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        );

        TextView closeButton = new TextView(this);
        closeButton.setText("✕");
        closeButton.setTextColor(Color.WHITE);
        closeButton.setTextSize(24);
        closeButton.setGravity(Gravity.CENTER);
        closeButton.setBackgroundColor(0x99000000);
        closeButton.setPadding(24, 12, 24, 12);

        FrameLayout.LayoutParams closeParams =
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START
            );

        closeParams.setMargins(20, 20, 0, 0);
        playerContainer.addView(closeButton, closeParams);

        closeButton.setOnClickListener(v -> closePlayer());

        rootLayout.addView(
            playerContainer,
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        );
    }

    private class CineFlixBridge {
        @android.webkit.JavascriptInterface
        public void playVideo(String videoUrl, String title) {
            runOnUiThread(() -> startNativePlayer(videoUrl, title));
        }
    }

    private void startNativePlayer(String videoUrl, String title) {
        try {
            Uri uri = Uri.parse(videoUrl);

            if (!"https".equals(uri.getScheme())
                || uri.getHost() == null) {
                return;
            }

            Map<String, String> headers = new HashMap<>();
            headers.put("Referer", SITE_URL);

            String cookie = CookieManager
                .getInstance()
                .getCookie(videoUrl);

            if (cookie != null && uri.getHost().equals(SITE_HOST)) {
                headers.put("Cookie", cookie);
            }

            DefaultHttpDataSource.Factory httpFactory =
                new DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(headers);

            DefaultDataSource.Factory dataFactory =
                new DefaultDataSource.Factory(this, httpFactory);

            DefaultMediaSourceFactory mediaFactory =
                new DefaultMediaSourceFactory(dataFactory);

            releasePlayer();

            player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(mediaFactory)
                .build();

            playerView.setPlayer(player);

            MediaItem.Builder itemBuilder =
                new MediaItem.Builder().setUri(uri);

            String path = uri.getPath();

            if (path != null) {
                if (path.endsWith(".m3u8")) {
                    itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8);
                } else if (path.endsWith(".mpd")) {
                    itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD);
                }
            }

            player.setMediaItem(itemBuilder.build());
            player.prepare();
            player.play();

            playerContainer.setVisibility(View.VISIBLE);

        } catch (Exception e) {
            closePlayer();
        }
    }

    private void closePlayer() {
        releasePlayer();
        playerContainer.setVisibility(View.GONE);
        setRequestedOrientation(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        );
    }

    private void releasePlayer() {
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (introShowing) {
            handler.removeCallbacks(slideRunnable);
            finishSlideshow();
        } else if (playerContainer != null
            && playerContainer.getVisibility() == View.VISIBLE) {
            closePlayer();
        } else if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();

        if (player != null) player.pause();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();

        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(slideRunnable);
        releasePlayer();

        if (webView != null) {
            webView.destroy();
        }

        super.onDestroy();
    }
}
