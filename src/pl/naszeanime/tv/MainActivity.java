package pl.naszeanime.tv;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * NaszeAnime TV. The UI is the TV version of the site (naszeanime.pl/tv) in a full screen WebView, wrapped
 * in a native shell so it behaves like any other TV app:
 * - a native start screen until the first page is ready,
 * - a native "no internet" screen that goes away by itself when the network is back,
 * - the app never leaves /tv (other pages of the site map to their TV version, other sites don't open),
 * - Back goes to the page first (closes dialogs, goes back a screen); on the home screen it leaves the app
 *   after a second press, like native apps do.
 * The site recognises the app by "NaszeAnimeTV" in the user agent.
 */
public class MainActivity extends Activity {
    private static final String TAG = "NaszeAnimeTV";
    private static final String HOST = "naszeanime.pl";
    private static final String ORIGIN = "https://" + HOST;
    private static final String START_URL = ORIGIN + "/tv";
    private static final int BACKGROUND = Color.rgb(7, 7, 10);
    private static final int ACCENT = Color.rgb(139, 92, 246);
    private static final long EXIT_WINDOW_MS = 2000;

    /** Sends Back to the page as a "GoBack" key; answers false when the page can't handle it (not loaded yet). */
    private static final String BACK_JS = "(function(){"
            + "if(!('tvBack' in document.documentElement.dataset))return false;"
            + "var t=document.activeElement||document.body;"
            + "t.dispatchEvent(new KeyboardEvent('keydown',{key:'GoBack',bubbles:true,cancelable:true}));"
            + "return true})()";

    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private View splash;
    private ImageView splashLogo;
    private ProgressBar splashProgress;
    private boolean splashLeaving;
    private long introStartedAt;
    private static final long INTRO_MS = 1700;
    private final Runnable hideSplashLater = this::hideSplash;
    private View offline;
    private Button retry;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private ConnectivityManager.NetworkCallback networkCallback;
    /** The last page load failed: reload it once the network is back */
    private boolean loadFailed;
    private Cursor cursor;
    private TextView cursorHint;
    private boolean cursorMode;
    private long lastBackAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setBackgroundColor(BACKGROUND);

        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        web = createWebView();
        root.addView(web, matchParent());
        offline = createOfflineScreen();
        offline.setVisibility(View.GONE);
        root.addView(offline, matchParent());
        cursor = new Cursor(this, getResources().getDisplayMetrics().density);
        cursor.setVisibility(View.GONE);
        root.addView(cursor, matchParent());
        cursorHint = createCursorHint();
        cursorHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hintParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hintParams.topMargin = dp(28);
        root.addView(cursorHint, hintParams);
        splash = createSplash();
        root.addView(splash, matchParent());
        setContentView(root);

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
            hideSplash();
        } else {
            web.loadUrl(START_URL);
        }
        if (!isOnline()) showOffline();
        watchNetwork();
        web.requestFocus();
    }

    // ---------------------------------------------------------------- WebView

    private WebView createWebView() {
        WebView view = new WebView(this);
        view.setBackgroundColor(BACKGROUND);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        // Nothing that gives away a web page: no scrollbars, glow, text selection or long-press menus
        view.setVerticalScrollBarEnabled(false);
        view.setHorizontalScrollBarEnabled(false);
        view.setOverScrollMode(View.OVER_SCROLL_NEVER);
        view.setLongClickable(false);
        view.setOnLongClickListener(v -> true);
        view.setHapticFeedbackEnabled(false);

        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        // The system font size setting would break the TV layout, it is sized for 10 feet already
        settings.setTextZoom(100);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setUserAgentString(settings.getUserAgentString() + " NaszeAnimeTV/" + BuildInfo.VERSION);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);

        // window.NaszeAnimeTV.exit(): the page's Back on the home screen (useRemoteNavigation.ts)
        view.addJavascriptInterface(new Bridge(), "NaszeAnimeTV");

        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                String target = tvUrlFor(request.getUrl());
                if (target == null) return true; // another site: nothing to do on a TV
                if (target.equals(request.getUrl().toString())) return false;
                v.loadUrl(target);
                return true;
            }

            // Client side navigations (history.pushState) never reach shouldOverrideUrlLoading
            @Override
            public void doUpdateVisitedHistory(WebView v, String url, boolean isReload) {
                String target = tvUrlFor(Uri.parse(url));
                if (target == null) v.loadUrl(START_URL);
                else if (!target.equals(url)) v.loadUrl(target);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!loadFailed) hideSplash();
                checkForChallenge();
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame()) return;
                Log.e(TAG, "Loading " + request.getUrl() + " failed: " + error.getDescription());
                loadFailed = true;
                v.stopLoading();
                showOffline();
            }

            // A crashed or killed renderer would leave a dead screen: start over
            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                Log.e(TAG, "WebView renderer gone, restarting the app");
                recreate();
                return true;
            }
        });

        // Element fullscreen of the player (requestFullscreen) comes here as a custom view
        view.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View customView, CustomViewCallback callback) {
                fullscreenView = customView;
                fullscreenCallback = callback;
                root.addView(customView, matchParent());
            }

            @Override
            public void onProgressChanged(WebView v, int progress) {
                if (splashProgress != null) splashProgress.setProgress(progress);
            }

            @Override
            public void onHideCustomView() {
                leaveFullscreen();
            }

            // Page errors end up in `adb logcat -s NaszeAnimeTV`
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.e(TAG, message.message() + " (" + message.sourceId() + ":" + message.lineNumber() + ")");
                }
                return true;
            }
        });
        return view;
    }

    /**
     * Where a link may go inside the app: TV pages as they are, other pages of the site to their TV version
     * (an anime page to the TV anime page, the rest to the TV home screen), null for other sites.
     */
    static String tvUrlFor(Uri url) {
        String host = url.getHost() == null ? "" : url.getHost();
        if (!host.equals(HOST) && !host.equals("www." + HOST)) return null;
        String path = url.getPath() == null ? "/" : url.getPath();
        if (path.equals("/tv") || path.startsWith("/tv/")) return url.toString();
        String[] parts = path.split("/");
        if (parts.length >= 3 && parts[1].equals("anime") && !parts[2].isEmpty()) {
            return ORIGIN + "/tv/anime/" + parts[2];
        }
        return START_URL;
    }

    private final class Bridge {
        @JavascriptInterface
        public void exit() {
            main.post(MainActivity.this::exitOnSecondPress);
        }
    }

    // ---------------------------------------------------------------- Cloudflare check: remote as a mouse

    /** True on Cloudflare's "verify you are human" page (it may show up before the site on some devices) */
    private static final String CHALLENGE_JS = "(function(){return !!(document.querySelector("
            + "'iframe[src*=\\\"challenges.cloudflare.com\\\"],script[src*=\\\"challenge-platform\\\"],#challenge-form')"
            + "||/^Just a moment/.test(document.title))})()";

    /**
     * The check box of that page lives in Cloudflare's frame, out of reach of the remote's arrows. Like TV
     * browsers do, the arrows then move a pointer and OK taps where it points. The person still does the
     * check themselves, the app only turns the remote into a mouse.
     */
    private void checkForChallenge() {
        web.evaluateJavascript(CHALLENGE_JS, result -> setCursorMode("true".equals(result)));
        // The page may turn into the site (or the other way) without a new page load
        main.removeCallbacks(challengePoll);
        main.postDelayed(challengePoll, 1500);
    }

    private final Runnable challengePoll = () -> {
        if (cursorMode || isChallengeUrl(web.getUrl())) checkForChallenge();
    };

    private static boolean isChallengeUrl(String url) {
        return url != null && url.contains("__cf_chl");
    }

    private void setCursorMode(boolean on) {
        if (on == cursorMode) return;
        cursorMode = on;
        if (on) {
            cursor.moveTo(root.getWidth() / 2f, root.getHeight() / 2f);
            cursor.setVisibility(View.VISIBLE);
            cursorHint.setVisibility(View.VISIBLE);
            cursor.bringToFront();
            cursorHint.bringToFront();
        } else {
            cursor.setVisibility(View.GONE);
            cursorHint.setVisibility(View.GONE);
            web.requestFocus();
        }
    }

    /** Arrows move the pointer (faster while held), OK taps under it */
    private boolean handleCursorKey(KeyEvent event) {
        int code = event.getKeyCode();
        float step = dp(Math.min(36, 10 + event.getRepeatCount() * 3));
        float dx = 0, dy = 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: dx = -step; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: dx = step; break;
            case KeyEvent.KEYCODE_DPAD_UP: dy = -step; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: dy = step; break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (event.getAction() == KeyEvent.ACTION_UP) tapAt(cursor.x, cursor.y);
                return true;
            default:
                return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            cursor.moveTo(Math.max(0, Math.min(root.getWidth(), cursor.x + dx)),
                    Math.max(0, Math.min(root.getHeight(), cursor.y + dy)));
        }
        return true;
    }

    private void tapAt(float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
        android.view.MotionEvent up = android.view.MotionEvent.obtain(now, now + 60, android.view.MotionEvent.ACTION_UP, x, y, 0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        web.dispatchTouchEvent(down);
        web.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
        cursor.pulse();
    }

    /** The pointer: a white ring with a dark edge, visible on any background */
    private static final class Cursor extends View {
        float x;
        float y;
        private final android.graphics.Paint fill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint edge = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final float radius;

        Cursor(Context context, float density) {
            super(context);
            radius = 14 * density;
            fill.setColor(Color.argb(150, 255, 255, 255));
            edge.setStyle(android.graphics.Paint.Style.STROKE);
            edge.setStrokeWidth(3 * density);
            edge.setColor(Color.argb(200, 0, 0, 0));
        }

        void moveTo(float nx, float ny) {
            x = nx;
            y = ny;
            invalidate();
        }

        void pulse() {
            animate().scaleX(0.7f).scaleY(0.7f).setDuration(80)
                    .withEndAction(() -> animate().scaleX(1f).scaleY(1f).setDuration(120));
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            setPivotX(x);
            setPivotY(y);
            canvas.drawCircle(x, y, radius, fill);
            canvas.drawCircle(x, y, radius, edge);
        }
    }

    private TextView createCursorHint() {
        TextView hint = text("Weryfikacja Cloudflare: przesuń kursor strzałkami na pole wyboru i naciśnij OK", 18,
                Color.WHITE, true);
        hint.setPadding(dp(28), dp(14), dp(28), dp(14));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(220, 20, 20, 24));
        background.setCornerRadius(dp(999));
        hint.setBackground(background);
        return hint;
    }

    // ---------------------------------------------------------------- Back

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (cursorMode && fullscreenView == null && offline.getVisibility() != View.VISIBLE && handleCursorKey(event)) {
            return true;
        }
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
        if (event.getAction() == KeyEvent.ACTION_UP) onBack();
        return true;
    }

    private void onBack() {
        if (fullscreenView != null) {
            leaveFullscreen();
            return;
        }
        if (offline.getVisibility() == View.VISIBLE || splash.getVisibility() == View.VISIBLE) {
            exitOnSecondPress();
            return;
        }
        // The page decides (closes a dialog, goes back a screen, or calls NaszeAnimeTV.exit() on home)
        web.evaluateJavascript(BACK_JS, handled -> {
            if ("true".equals(handled)) return;
            if (web.canGoBack()) web.goBack();
            else exitOnSecondPress();
        });
    }

    private void exitOnSecondPress() {
        long now = System.currentTimeMillis();
        if (now - lastBackAt < EXIT_WINDOW_MS) {
            finish();
            return;
        }
        lastBackAt = now;
        Toast.makeText(this, "Naciśnij Wstecz jeszcze raz, aby wyjść", Toast.LENGTH_SHORT).show();
    }

    private void leaveFullscreen() {
        if (fullscreenView == null) return;
        root.removeView(fullscreenView);
        fullscreenView = null;
        if (fullscreenCallback != null) fullscreenCallback.onCustomViewHidden();
        fullscreenCallback = null;
        web.requestFocus();
    }

    // ---------------------------------------------------------------- Network

    private boolean isOnline() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        if (Build.VERSION.SDK_INT >= 23) {
            Network network = cm.getActiveNetwork();
            NetworkCapabilities caps = network == null ? null : cm.getNetworkCapabilities(network);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }
        NetworkInfo info = cm.getActiveNetworkInfo();
        return info != null && info.isConnected();
    }

    private void watchNetwork() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                main.post(MainActivity.this::onNetworkBack);
            }

            @Override
            public void onLost(Network network) {
                // Another network (e.g. Ethernet next to Wi-Fi) may still be up
                main.postDelayed(() -> {
                    if (!isOnline()) showOffline();
                }, 1500);
            }
        };
        try {
            cm.registerNetworkCallback(
                    new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                    networkCallback);
        } catch (RuntimeException e) {
            Log.e(TAG, "Watching the network failed, the retry button still works", e);
            networkCallback = null;
        }
    }

    private void onNetworkBack() {
        if (offline.getVisibility() != View.VISIBLE) return;
        reloadAfterOffline();
    }

    private void reloadAfterOffline() {
        if (!isOnline()) {
            Toast.makeText(this, "Nadal brak internetu", Toast.LENGTH_SHORT).show();
            return;
        }
        offline.setVisibility(View.GONE);
        if (loadFailed) {
            loadFailed = false;
            String url = web.getUrl();
            web.loadUrl(url == null || !url.startsWith(ORIGIN) ? START_URL : url);
        }
        web.requestFocus();
    }

    private void showOffline() {
        hideSplash();
        if (fullscreenView != null) leaveFullscreen();
        offline.setVisibility(View.VISIBLE);
        offline.bringToFront();
        retry.requestFocus();
    }

    // ---------------------------------------------------------------- Native screens

    /**
     * Apple TV style start: pure black, the logo fades in and settles, a hairline progress bar shows up only
     * when loading takes a while, and the logo zooms gently into the app when the page is ready.
     */
    private View createSplash() {
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);

        // Like a streaming app intro: the N of the wordmark draws its outline, fills with white, and grows a little
        splashLogo = new ImageView(this);
        final android.graphics.drawable.AnimatedVectorDrawable intro = (android.graphics.drawable.AnimatedVectorDrawable)
                getDrawable(getResources().getIdentifier("n_logo_animated", "drawable", getPackageName()));
        splashLogo.setImageDrawable(intro);
        FrameLayout.LayoutParams logoParams = new FrameLayout.LayoutParams(dp(110), dp(150), Gravity.CENTER);
        box.addView(splashLogo, logoParams);
        splashLogo.setScaleX(0.94f);
        splashLogo.setScaleY(0.94f);
        // A vector animation started before the view is on screen never plays: start with the first frame
        splashLogo.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                splashLogo.getViewTreeObserver().removeOnPreDrawListener(this);
                introStartedAt = android.os.SystemClock.uptimeMillis();
                if (intro != null) intro.start();
                splashLogo.animate().scaleX(1f).scaleY(1f).setStartDelay(150).setDuration(1600)
                        .setInterpolator(new DecelerateInterpolator(1.5f));
                return true;
            }
        });

        // Hairline progress: white on a faint track, rounded, 180 dp wide
        splashProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        splashProgress.setMax(100);
        GradientDrawable track = rounded(Color.argb(38, 255, 255, 255));
        ClipDrawable fill = new ClipDrawable(rounded(Color.WHITE), Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable bar = new LayerDrawable(new android.graphics.drawable.Drawable[] {track, fill});
        bar.setId(0, android.R.id.background);
        bar.setId(1, android.R.id.progress);
        splashProgress.setProgressDrawable(bar);
        FrameLayout.LayoutParams barParams = new FrameLayout.LayoutParams(dp(180), dp(3), Gravity.CENTER);
        barParams.topMargin = dp(140);
        box.addView(splashProgress, barParams);
        splashProgress.setAlpha(0f);
        splashProgress.animate().alpha(1f).setStartDelay(1500).setDuration(400);
        return box;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(2));
        return shape;
    }

    private void hideSplash() {
        if (splash.getVisibility() != View.VISIBLE || splashLeaving) return;
        // The intro always plays to the end (the N filled), even when the page is quicker
        long left = introStartedAt == 0 ? INTRO_MS : INTRO_MS - (android.os.SystemClock.uptimeMillis() - introStartedAt);
        if (left > 0) {
            main.removeCallbacks(hideSplashLater);
            main.postDelayed(hideSplashLater, left);
            return;
        }
        splashLeaving = true;
        splashProgress.animate().cancel();
        splashProgress.animate().alpha(0f).setStartDelay(0).setDuration(150);
        splashLogo.animate().cancel();
        splashLogo.animate().scaleX(1.12f).scaleY(1.12f).alpha(0f).setStartDelay(0).setDuration(380)
                .setInterpolator(new AccelerateInterpolator(1.5f));
        splash.animate().alpha(0f).setStartDelay(120).setDuration(380).setListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                splash.setVisibility(View.GONE);
            }
        });
    }

    private View createOfflineScreen() {
        LinearLayout box = column();
        box.setClickable(true); // the page underneath must not get clicks

        box.addView(text("⚠", 64, ACCENT, false));
        TextView title = text("Brak połączenia z internetem", 40, Color.WHITE, true);
        title.setPadding(0, dp(16), 0, dp(12));
        box.addView(title);
        TextView body = text("Sprawdź Wi-Fi albo kabel sieciowy. Gdy internet wróci, NaszeAnime wróci samo.", 20,
                Color.argb(170, 255, 255, 255), false);
        body.setMaxWidth(dp(640));
        body.setPadding(0, 0, 0, dp(36));
        box.addView(body);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        // Room for the focused button to grow without being clipped
        buttons.setClipChildren(false);
        buttons.setClipToPadding(false);
        buttons.setPadding(dp(16), dp(12), dp(16), dp(12));
        box.setClipChildren(false);
        retry = button("Spróbuj ponownie");
        retry.setOnClickListener(v -> reloadAfterOffline());
        buttons.addView(retry);
        Button settings = button("Ustawienia sieci");
        settings.setOnClickListener(v -> openNetworkSettings());
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = dp(20);
        buttons.addView(settings, gap);
        box.addView(buttons);
        return box;
    }

    private void openNetworkSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No Wi-Fi settings screen, opening the system settings", e);
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (ActivityNotFoundException e2) {
                Log.e(TAG, "No settings screen on this device", e2);
                Toast.makeText(this, "Otwórz ustawienia sieci w telewizorze", Toast.LENGTH_LONG).show();
            }
        }
    }

    private LinearLayout column() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(BACKGROUND);
        return box;
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    /** A pill button that lights up white when the remote focuses it, like the rest of the app */
    private Button button(String label) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(dp(36), dp(14), dp(36), dp(14));
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[] {android.R.attr.state_focused}, pill(Color.WHITE));
        background.addState(new int[] {}, pill(Color.argb(30, 255, 255, 255)));
        view.setBackground(background);
        view.setTextColor(new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {}}, new int[] {Color.BLACK, Color.WHITE}));
        view.setStateListAnimator(null);
        view.setOnFocusChangeListener((v, focused) ->
                v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(120));
        return view;
    }

    private GradientDrawable pill(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(999));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    // ---------------------------------------------------------------- Lifecycle

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        if (offline.getVisibility() == View.VISIBLE && isOnline()) reloadAfterOffline();
    }

    @Override
    protected void onDestroy() {
        if (networkCallback != null) {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            try {
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (RuntimeException e) {
                Log.w(TAG, "Unregistering the network callback failed", e);
            }
        }
        main.removeCallbacksAndMessages(null);
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
