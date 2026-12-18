
package com.cineflix.movie;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.view.View;
import android.view.Gravity;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebSettings;
import android.webkit.WebChromeClient;
import android.webkit.JavascriptInterface;
import android.webkit.CookieManager;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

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
    private PlayerView playerView;
    private ExoPlayer player;

    private final String SITE_URL =
        "https://cineflix-ib2u.onrender.com/";

    private final String SITE_HOST =
        "cineflix-ib2u.onrender.com";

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

        webView.setBackgroundColor(Color.BLACK);

        webView.addJavascriptInterface(
            new CineFlixBridge(),
            "CineFlixNative"
        );

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(
                WebView view,
                android.webkit.WebResourceRequest request
            ) {
                Uri uri = request.getUrl();

                if ("https".equals(uri.getScheme())
                    && SITE_HOST.equals(uri.getHost())) {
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
                progressBar.setVisibility(
                    progress == 100 ? View.GONE : View.VISIBLE
                );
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

        createPlayerView();

        setContentView(rootLayout);

        webView.loadUrl(SITE_URL + "visitor-login.html");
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

        @JavascriptInterface
        public void playVideo(String videoUrl, String title) {

            runOnUiThread(() -> {
                startNativePlayer(videoUrl, title);
            });
        }
    }

    private void startNativePlayer(
        String videoUrl,
        String title
    ) {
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

            if (cookie != null
                && uri.getHost().equals(SITE_HOST)) {
                headers.put("Cookie", cookie);
            }

            DefaultHttpDataSource.Factory httpFactory =
                new DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(headers);

            DefaultDataSource.Factory dataFactory =
                new DefaultDataSource.Factory(
                    this,
                    httpFactory
                );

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
                    itemBuilder.setMimeType(
                        MimeTypes.APPLICATION_M3U8
                    );
                } else if (path.endsWith(".mpd")) {
                    itemBuilder.setMimeType(
                        MimeTypes.APPLICATION_MPD
                    );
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
        if (playerContainer != null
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

        if (player != null) {
            player.pause();
        }

        if (webView != null) {
            webView.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();

        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        releasePlayer();

        if (webView != null) {
            webView.destroy();
        }

        super.onDestroy();
    }
}
