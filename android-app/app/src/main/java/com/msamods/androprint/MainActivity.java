package com.msamods.androprint;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import androidx.core.app.NotificationCompat;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Window;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.net.http.SslError;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.Log;
import android.view.View;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Set;

/**
 * AndroPrint Main Activity
 * Features Native Controller HUD + In-App Fullscreen WebView with Auto-SSL & Strict No-Zoom.
 * Includes In-App GitHub Releases Auto-Updater with 1-Click APK Installer.
 *
 * Developed By : MSA MODS x WhatYouWantKerala
 */
public class MainActivity extends AppCompatActivity {

    private TextView tvServerStatus;
    private TextView tvServerUrl;
    private TextView tvDeviceIp;
    private TextView tvLogConsole;
    private Button btnToggleServer;
    private Button btnOpenDashboard;
    private Button btnCheckUpdate;

    private Button btnTabHud;
    private Button btnTabDashboard;
    private LinearLayout layoutHud;
    private ScrollView layoutHudScroll;
    private LinearLayout containerBluetoothList;
    private LinearLayout containerUsbList;
    private LinearLayout containerSavedPrinters;
    private Button btnScanBluetooth;
    private Button btnScanUsb;
    private Button btnRefreshNativePrinters;
    private Button btnScanLan;
    private Button btnAddLanPrinter;
    private Button btnConnectRelay;
    private Button btnRefreshJobs;
    private Button btnClearJobs;
    private Button btnGeneratePairCode;
    private Button btnRefreshClients;
    private Button btnRefreshVirtual;
    private Button btnSaveNativeSettings;
    private LinearLayout containerNativeJobs;
    private LinearLayout containerNativeClients;
    private LinearLayout containerNativeVirtual;
    private TextView tvGeneratedPairCode;
    private Switch swUseSsl;
    private Switch swCustomProtocol;
    private Switch swMdns;
    private EditText etRelayPairCode;
    private EditText etRelaySocketUrl;
    private TextView tvRelayBadge;
    private WebView webView;

    private boolean isServerRunning = false;
    private int currentPort = 3000;
    private String localDashboardUrl = "http://localhost:3000/dashboard.html";
    private String currentAppVersion = "2.0.1";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Bind Views
        tvServerStatus = findViewById(R.id.tvServerStatus);
        tvServerUrl = findViewById(R.id.tvServerUrl);
        tvDeviceIp = findViewById(R.id.tvDeviceIp);
        tvLogConsole = findViewById(R.id.tvLogConsole);
        btnToggleServer = findViewById(R.id.btnToggleServer);
        btnOpenDashboard = findViewById(R.id.btnOpenDashboard);
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate);

        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            currentAppVersion = pInfo.versionName;
            btnCheckUpdate.setText("CHECK FOR UPDATES (v" + currentAppVersion + ")");
        } catch (Exception ignored) {}

        btnCheckUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkForUpdates(true);
            }
        });

        btnTabHud = findViewById(R.id.btnTabHud);
        btnTabDashboard = findViewById(R.id.btnTabDashboard);
        layoutHud = findViewById(R.id.layoutHud);
        layoutHudScroll = findViewById(R.id.layoutHudScroll);
        containerBluetoothList = findViewById(R.id.containerBluetoothList);
        containerUsbList = findViewById(R.id.containerUsbList);
        containerSavedPrinters = findViewById(R.id.containerSavedPrinters);
        btnScanBluetooth = findViewById(R.id.btnScanBluetooth);
        btnScanUsb = findViewById(R.id.btnScanUsb);
        btnRefreshNativePrinters = findViewById(R.id.btnRefreshNativePrinters);
        btnScanLan = findViewById(R.id.btnScanLan);
        btnAddLanPrinter = findViewById(R.id.btnAddLanPrinter);
        btnConnectRelay = findViewById(R.id.btnConnectRelay);
        btnRefreshJobs = findViewById(R.id.btnRefreshJobs);
        btnClearJobs = findViewById(R.id.btnClearJobs);
        btnGeneratePairCode = findViewById(R.id.btnGeneratePairCode);
        btnRefreshClients = findViewById(R.id.btnRefreshClients);
        btnRefreshVirtual = findViewById(R.id.btnRefreshVirtual);
        btnSaveNativeSettings = findViewById(R.id.btnSaveNativeSettings);
        containerNativeJobs = findViewById(R.id.containerNativeJobs);
        containerNativeClients = findViewById(R.id.containerNativeClients);
        containerNativeVirtual = findViewById(R.id.containerNativeVirtual);
        tvGeneratedPairCode = findViewById(R.id.tvGeneratedPairCode);
        swUseSsl = findViewById(R.id.swUseSsl);
        swCustomProtocol = findViewById(R.id.swCustomProtocol);
        swMdns = findViewById(R.id.swMdns);
        etRelayPairCode = findViewById(R.id.etRelayPairCode);
        etRelaySocketUrl = findViewById(R.id.etRelaySocketUrl);
        tvRelayBadge = findViewById(R.id.tvRelayBadge);
        webView = findViewById(R.id.webView);

        currentPort = readConfiguredPort();
        localDashboardUrl = "http://localhost:" + currentPort + "/dashboard.html";

        detectWifiIp();
        setupWebView();
        handleDeepLinkIntent(getIntent());

        // Request Notification permission for Android 13+ (API 33+)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }

        // Request Battery Optimization Exemption for 24/7 continuous printing
        requestBatteryOptimizationExemption();

        // Save autostart configuration as enabled by default
        try {
            getSharedPreferences("server_state", Context.MODE_PRIVATE).edit().putBoolean("autostart_on_boot", true).apply();
        } catch (Throwable ignored) {}

        // Check if service is already running (respecting manual_stop)
        boolean manualStop = false;
        try {
            manualStop = getSharedPreferences("server_state", Context.MODE_PRIVATE).getBoolean("manual_stop", false);
        } catch (Throwable ignored) {}

        isServerRunning = PrintServerService.isServerRunning(this);
        if (!isServerRunning && !manualStop) {
            // Autostart daemon on app launch only if user did not manually stop it
            Intent serviceIntent = new Intent(this, PrintServerService.class);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent);
                } else {
                    startService(serviceIntent);
                }
                isServerRunning = true;
            } catch (Throwable t) {
                Log.w("AndroPrint", "Autostart daemon on launch: " + t.getMessage());
            }
        }
        updateServerUiState(isServerRunning);

        btnToggleServer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleServer();
            }
        });

        btnOpenDashboard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToTab(false);
            }
        });

        btnTabHud.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToTab(true);
            }
        });

        btnTabDashboard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchToTab(false);
            }
        });

        btnScanBluetooth.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scanBluetoothAndRender();
            }
        });

        btnScanUsb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scanUsbAndRender();
            }
        });

        btnRefreshNativePrinters.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshSavedPrintersNative();
            }
        });

        btnAddLanPrinter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddLanPrinterDialog();
            }
        });

        btnConnectRelay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                connectCloudRelayNative();
            }
        });

        btnScanLan.setOnClickListener(v -> scanLanPrintersNative());
        btnRefreshJobs.setOnClickListener(v -> refreshJobsNative());
        btnClearJobs.setOnClickListener(v -> clearJobsNative());
        btnGeneratePairCode.setOnClickListener(v -> generatePairCodeNative());
        btnRefreshClients.setOnClickListener(v -> refreshClientsNative());
        btnRefreshVirtual.setOnClickListener(v -> refreshVirtualLabNative());
        btnSaveNativeSettings.setOnClickListener(v -> saveNativeProtocolSettings());

        loadRelayStateNative();
        loadNativeProtocolSettings();

        // Initial native hardware scan
        scanUsbAndRender();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            scanBluetoothAndRender();
        }
    }

    private void switchToTab(boolean showHud) {
        if (showHud) {
            layoutHudScroll.setVisibility(View.VISIBLE);
            layoutHud.setVisibility(View.VISIBLE);
            webView.setVisibility(View.GONE);
            btnTabHud.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF4F46E5));
            btnTabHud.setTextColor(0xFFFFFFFF);
            btnTabDashboard.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFF1F5F9));
            btnTabDashboard.setTextColor(0xFF475569);
        } else {
            layoutHudScroll.setVisibility(View.GONE);
            layoutHud.setVisibility(View.GONE);
            webView.setVisibility(View.VISIBLE);
            btnTabDashboard.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF4F46E5));
            btnTabDashboard.setTextColor(0xFFFFFFFF);
            btnTabHud.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFF1F5F9));
            btnTabHud.setTextColor(0xFF475569);

            // Load dashboard if needed or if port changed or if previous load failed
            String currentUrl = webView.getUrl();
            if (currentUrl == null || currentUrl.isEmpty() || !currentUrl.contains(":" + currentPort + "/") || currentUrl.startsWith("data:")) {
                webView.loadUrl(localDashboardUrl);
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);

        // Strict Mobile No-Zooming Configuration
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                // Auto-trust local print server SSL certificate on localhost & LAN
                handler.proceed();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                if (request != null && request.getUrl() != null) {
                    view.loadUrl(request.getUrl().toString());
                    return true;
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null) {
                    view.loadUrl(url);
                    return true;
                }
                return false;
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                super.onReceivedError(view, errorCode, description, failingUrl);
                if (failingUrl != null && failingUrl.startsWith("https://localhost:")) {
                    String httpFallback = failingUrl.replace("https://", "http://");
                    view.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            view.loadUrl(httpFallback);
                        }
                    }, 500);
                } else if (failingUrl != null && failingUrl.contains("localhost")) {
                    view.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (isServerRunning) {
                                view.loadUrl(localDashboardUrl);
                            }
                        }
                    }, 1500);
                }
            }
        });

        webView.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void checkUpdate() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        checkForUpdates(true);
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public void installUpdate(final String url, final String version) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        downloadAndInstallApk(url, version);
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public String getAppVersion() {
                return currentAppVersion;
            }

            @android.webkit.JavascriptInterface
            public void onPortChanged(final int newPort) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        updateActivePort(newPort);
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public int getActivePort() {
                return currentPort;
            }
        }, "AndroidApp");
    }

    public int readConfiguredPort() {
        try {
            File projectDir = NodeProjectManager.getProjectDir(this);
            File envFile = new File(projectDir, ".env");
            if (envFile.exists()) {
                java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(envFile));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.trim().startsWith("PORT=")) {
                        String portStr = line.trim().substring(5).trim();
                        int p = Integer.parseInt(portStr);
                        if (p >= 1024 && p <= 65535) {
                            reader.close();
                            return p;
                        }
                    }
                }
                reader.close();
            }
        } catch (Exception ignored) {}
        return 3000;
    }

    public void updateActivePort(int newPort) {
        if (newPort < 1024 || newPort > 65535) return;
        int oldPort = this.currentPort;
        this.currentPort = newPort;
        this.localDashboardUrl = "http://localhost:" + newPort + "/dashboard.html";
        updateServerUiState(isServerRunning);
        detectWifiIp();
        if (oldPort != newPort) {
            appendLog("[INFO] Active port switched to " + newPort);
            if (webView != null && webView.getVisibility() == View.VISIBLE) {
                webView.loadUrl(localDashboardUrl);
            }
        }
    }

    private void detectWifiIp() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                String ip = Formatter.formatIpAddress(wm.getConnectionInfo().getIpAddress());
                if (!ip.equals("0.0.0.0")) {
                    tvDeviceIp.setText("Wi-Fi IP: " + ip);
                    tvServerUrl.setText("LAN URL: http://" + ip + ":" + currentPort);
                } else {
                    tvDeviceIp.setText("Wi-Fi IP: Not Connected (Hotspot/Localhost only)");
                    tvServerUrl.setText("LAN URL: http://localhost:" + currentPort);
                }
            }
        } catch (Exception e) {
            tvDeviceIp.setText("Wi-Fi IP: " + e.getMessage());
        }
    }

    private void toggleServer() {
        Intent serviceIntent = new Intent(this, PrintServerService.class);

        boolean currentlyRunning = PrintServerService.isServerRunning(this) || isServerRunning;
        if (!currentlyRunning) {
            try {
                getSharedPreferences("server_state", Context.MODE_PRIVATE).edit().putBoolean("manual_stop", false).apply();
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent);
                } else {
                    startService(serviceIntent);
                }
                isServerRunning = true;
                updateServerUiState(true);
                appendLog("[INFO] Node.js Native Print Gateway starting on port " + currentPort + "...");
                appendLog("[INFO] Web Gateway: " + localDashboardUrl);
                Toast.makeText(this, "Print Server Started!", Toast.LENGTH_SHORT).show();

                // Refresh webview after delay to allow server listen
                webView.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        webView.loadUrl(localDashboardUrl);
                    }
                }, 2000);
            } catch (Throwable t) {
                appendLog("[ERROR] Failed to start service: " + t.getMessage());
                Toast.makeText(this, "Failed to start service: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else {
            try {
                getSharedPreferences("server_state", Context.MODE_PRIVATE).edit().putBoolean("manual_stop", true).apply();
                stopService(serviceIntent);
            } catch (Throwable ignored) {}
            isServerRunning = false;
            updateServerUiState(false);
            appendLog("[INFO] Print Gateway stopped.");
            Toast.makeText(this, "Print Server Stopped", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateServerUiState(boolean running) {
        if (running) {
            tvServerStatus.setText("Server Status: RUNNING (Port " + currentPort + ")");
            tvServerStatus.setTextColor(0xFF10B981); // Emerald Green
            btnToggleServer.setText("STOP PRINT SERVICE");
            btnToggleServer.setBackgroundColor(0xFFEF4444); // Red
        } else {
            tvServerStatus.setText("Server Status: STOPPED");
            tvServerStatus.setTextColor(0xFFEF4444);
            btnToggleServer.setText("START PRINT SERVICE");
            btnToggleServer.setBackgroundColor(0xFF10B981); // Green
        }
    }

    private void appendLog(String message) {
        tvLogConsole.append(message + "\n");
    }

    private android.os.Handler statusCheckHandler = new android.os.Handler();
    private Runnable statusCheckRunnable = new Runnable() {
        @Override
        public void run() {
            checkLivePortStatus();
            statusCheckHandler.postDelayed(this, 3000);
        }
    };

    private int consecutivePortFailures = 0;

    private void checkLivePortStatus() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean isProcessAlive = PrintServerService.isServerRunning(getApplicationContext());
                boolean isPortListening = false;
                try {
                    java.net.Socket socket = new java.net.Socket();
                    socket.connect(new java.net.InetSocketAddress("127.0.0.1", currentPort), 800);
                    socket.close();
                    isPortListening = true;
                } catch (Exception ignored) {
                    // Check if server is running on alternative standard ports (e.g. 3000 vs 3005)
                    int[] candidatePorts = new int[]{3000, 3005, 8080};
                    for (int cand : candidatePorts) {
                        if (cand == currentPort) continue;
                        try {
                            java.net.Socket testSock = new java.net.Socket();
                            testSock.connect(new java.net.InetSocketAddress("127.0.0.1", cand), 400);
                            testSock.close();
                            isPortListening = true;
                            final int matchedPort = cand;
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    updateActivePort(matchedPort);
                                }
                            });
                            break;
                        } catch (Exception ignoredAlt) {}
                    }
                }

                if (isPortListening || isProcessAlive) {
                    consecutivePortFailures = 0;
                } else {
                    consecutivePortFailures++;
                }

                // Server is alive if the :server process is running OR if port is responding
                final boolean isAlive = isProcessAlive || (consecutivePortFailures < 2);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isServerRunning != isAlive) {
                            isServerRunning = isAlive;
                            updateServerUiState(isAlive);
                        }
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        int savedPort = readConfiguredPort();
        if (savedPort != currentPort) {
            updateActivePort(savedPort);
        }
        checkLivePortStatus();
        statusCheckHandler.postDelayed(statusCheckRunnable, 3000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        statusCheckHandler.removeCallbacks(statusCheckRunnable);
    }

    private void checkForUpdates(final boolean userInitiated) {
        if (userInitiated) {
            Toast.makeText(this, "Checking GitHub for updates...", Toast.LENGTH_SHORT).show();
            btnCheckUpdate.setText("CHECKING...");
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL("https://api.github.com/repos/msamods/androprint/releases/latest");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestProperty("User-Agent", "AndroPrint-App");
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(6000);

                    if (conn.getResponseCode() == 200) {
                        InputStream in = conn.getInputStream();
                        java.util.Scanner scanner = new java.util.Scanner(in).useDelimiter("\\A");
                        String result = scanner.hasNext() ? scanner.next() : "";
                        in.close();

                        JSONObject release = new JSONObject(result);
                        final String tagName = release.optString("tag_name", "").replace("v", "");
                        final String releaseNotes = release.optString("body", "New features & performance improvements.");

                        String apkDownloadUrl = null;
                        JSONArray assets = release.optJSONArray("assets");
                        if (assets != null) {
                            for (int i = 0; i < assets.length(); i++) {
                                JSONObject asset = assets.getJSONObject(i);
                                String name = asset.optString("name", "");
                                if (name.endsWith(".apk")) {
                                    apkDownloadUrl = asset.optString("browser_download_url", "");
                                    break;
                                }
                            }
                        }

                        final String finalApkUrl = apkDownloadUrl;
                        final boolean isNewer = isVersionNewer(tagName, currentAppVersion);

                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                btnCheckUpdate.setText("CHECK FOR UPDATES (v" + currentAppVersion + ")");
                                if (isNewer && finalApkUrl != null && !finalApkUrl.isEmpty()) {
                                    showUpdateNotification(tagName);
                                    showUpdateDialog(tagName, releaseNotes, finalApkUrl);
                                } else if (userInitiated) {
                                    Toast.makeText(MainActivity.this, "AndroPrint is up to date (v" + currentAppVersion + ")!", Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    } else if (userInitiated) {
                        final int code = conn.getResponseCode();
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                btnCheckUpdate.setText("CHECK FOR UPDATES (v" + currentAppVersion + ")");
                                Toast.makeText(MainActivity.this, "Could not check updates (HTTP " + code + ")", Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btnCheckUpdate.setText("CHECK FOR UPDATES (v" + currentAppVersion + ")");
                            if (userInitiated) {
                                Toast.makeText(MainActivity.this, "Update check notice: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private boolean isVersionNewer(String latest, String current) {
        if (latest == null || latest.isEmpty()) return false;
        try {
            String[] lParts = latest.split("\\.");
            String[] cParts = current.split("\\.");
            int length = Math.max(lParts.length, cParts.length);
            for (int i = 0; i < length; i++) {
                int l = i < lParts.length ? Integer.parseInt(lParts[i].replaceAll("[^0-9]", "")) : 0;
                int c = i < cParts.length ? Integer.parseInt(cParts[i].replaceAll("[^0-9]", "")) : 0;
                if (l > c) return true;
                if (l < c) return false;
            }
        } catch (Exception ignored) {}
        return !latest.equals(current);
    }

    private void showUpdateNotification(String newVersion) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = "androprint_updates";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(channelId, "App Updates", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            Intent tapIntent = new Intent(this, MainActivity.class);
            tapIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 302, tapIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, channelId)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("New update v" + newVersion + " has been released!")
                    .setContentText("Click and update here inside AndroPrint.")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setPriority(NotificationCompat.PRIORITY_HIGH);
            nm.notify(3020, builder.build());
        } catch (Throwable ignored) {}
    }

    private void showUpdateDialog(final String newVersion, String notes, final String downloadUrl) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_update_available);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.90);
            dialog.getWindow().setLayout(width, LinearLayout.LayoutParams.WRAP_CONTENT);
        }

        TextView tvTitle = dialog.findViewById(R.id.tvUpdateTitle);
        TextView tvSubtitle = dialog.findViewById(R.id.tvUpdateSubtitle);
        TextView tvNotes = dialog.findViewById(R.id.tvUpdateNotes);
        Button btnLater = dialog.findViewById(R.id.btnUpdateLater);
        Button btnNow = dialog.findViewById(R.id.btnUpdateNow);

        tvTitle.setText("AndroPrint v" + newVersion);
        tvSubtitle.setText("Installed: v" + currentAppVersion);
        tvNotes.setText((notes != null && !notes.trim().isEmpty())
                ? notes.trim()
                : "New features, performance improvements, and stability fixes.");

        btnLater.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        btnNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                downloadAndInstallApk(downloadUrl, newVersion);
            }
        });

        dialog.show();
    }

    private void downloadAndInstallApk(final String downloadUrl, final String version) {
        // Check unknown source install permission on Android 8+ (Oreo+)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            if (!getPackageManager().canRequestPackageInstalls()) {
                new AlertDialog.Builder(this)
                        .setTitle("Permission Required")
                        .setMessage("To install updates directly inside AndroPrint, please enable 'Allow from this source'.")
                        .setPositiveButton("OPEN SETTINGS", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                intent.setData(Uri.parse("package:" + getPackageName()));
                                startActivity(intent);
                            }
                        })
                        .setNegativeButton("CANCEL", null)
                        .show();
                return;
            }
        }

        final Dialog progressDialog = new Dialog(this);
        progressDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        progressDialog.setContentView(R.layout.dialog_update_progress);
        progressDialog.setCancelable(false);
        if (progressDialog.getWindow() != null) {
            progressDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88);
            progressDialog.getWindow().setLayout(width, LinearLayout.LayoutParams.WRAP_CONTENT);
        }

        final TextView tvDownloadTitle = progressDialog.findViewById(R.id.tvDownloadTitle);
        final TextView tvDownloadStatus = progressDialog.findViewById(R.id.tvDownloadStatus);
        final ProgressBar pbDownloadProgress = progressDialog.findViewById(R.id.pbDownloadProgress);
        final TextView tvDownloadPercent = progressDialog.findViewById(R.id.tvDownloadPercent);
        final TextView tvDownloadBytes = progressDialog.findViewById(R.id.tvDownloadBytes);

        tvDownloadTitle.setText("Updating to v" + version);
        tvDownloadStatus.setText("Downloading AndroPrint package...");
        pbDownloadProgress.setProgress(0);
        tvDownloadPercent.setText("0%");
        tvDownloadBytes.setText("0.0 MB");
        progressDialog.show();

        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection connection = null;
                try {
                    URL url = new URL(downloadUrl);
                    connection = (HttpURLConnection) url.openConnection();
                    connection.setRequestProperty("User-Agent", "AndroPrint-App");
                    connection.setInstanceFollowRedirects(true);
                    connection.connect();

                    int status = connection.getResponseCode();
                    if (status == HttpURLConnection.HTTP_MOVED_TEMP || status == HttpURLConnection.HTTP_MOVED_PERM || status == 307 || status == 302) {
                        String newUrl = connection.getHeaderField("Location");
                        connection.disconnect();
                        connection = (HttpURLConnection) new URL(newUrl).openConnection();
                        connection.setRequestProperty("User-Agent", "AndroPrint-App");
                        connection.connect();
                    }

                    final int fileLength = connection.getContentLength();
                    File destDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (destDir == null) destDir = getCacheDir();
                    final File apkFile = new File(destDir, "AndroPrint-v" + version + "-update.apk");

                    InputStream input = connection.getInputStream();
                    FileOutputStream output = new FileOutputStream(apkFile);

                    byte[] data = new byte[8192];
                    long total = 0;
                    int count;
                    long lastUiUpdate = 0;
                    while ((count = input.read(data)) != -1) {
                        total += count;
                        final long currentTotal = total;
                        long now = System.currentTimeMillis();
                        if (now - lastUiUpdate > 80 || (fileLength > 0 && currentTotal >= fileLength)) {
                            lastUiUpdate = now;
                            final int progress = fileLength > 0 ? (int) (currentTotal * 100 / fileLength) : 0;
                            final String bytesLabel = fileLength > 0
                                    ? String.format(java.util.Locale.US, "%.1f / %.1f MB", currentTotal / (1024.0 * 1024.0), fileLength / (1024.0 * 1024.0))
                                    : String.format(java.util.Locale.US, "%.1f MB", currentTotal / (1024.0 * 1024.0));
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    pbDownloadProgress.setProgress(progress);
                                    tvDownloadPercent.setText(progress + "%");
                                    tvDownloadBytes.setText(bytesLabel);
                                }
                            });
                        }
                        output.write(data, 0, count);
                    }

                    output.flush();
                    output.close();
                    input.close();

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            tvDownloadStatus.setText("Launching installer...");
                            progressDialog.dismiss();
                            installDownloadedApk(apkFile);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            progressDialog.dismiss();
                            Toast.makeText(MainActivity.this, "Download failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }
        }).start();
    }

    private void installDownloadedApk(File apkFile) {
        try {
            Uri apkUri = FileProvider.getUriForFile(
                    this,
                    getPackageName() + ".provider",
                    apkFile
            );

            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Failed to launch installer: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Intent intent = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                }
            } catch (Throwable t) {
                Log.w("AndroPrint", "Battery optimization prompt: " + t.getMessage());
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLinkIntent(intent);
    }

    private void handleDeepLinkIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data == null || !"androprint".equalsIgnoreCase(data.getScheme())) return;
        String host = data.getHost() != null ? data.getHost() : "dashboard";
        String query = data.getEncodedQuery() != null ? "?" + data.getEncodedQuery() : "";
        String targetPath = "/dashboard.html";
        if ("printers".equalsIgnoreCase(host)) targetPath = "/printer.html";
        else if ("jobs".equalsIgnoreCase(host)) targetPath = "/jobs.html";
        else if ("clients".equalsIgnoreCase(host) || "pair".equalsIgnoreCase(host)) targetPath = "/clients.html";
        else if ("cloud".equalsIgnoreCase(host)) targetPath = "/cloud.html";

        String proto = (localDashboardUrl != null && localDashboardUrl.startsWith("https")) ? "https" : "http";
        final String url = proto + "://localhost:" + currentPort + targetPath + query;
        runOnUiThread(() -> {
            try {
                if (webView != null) {
                    webView.loadUrl(url);
                }
            } catch (Throwable t) {
                Log.w("AndroPrint", "Deep link load error: " + t.getMessage());
            }
        });
    }

    private void scanBluetoothAndRender() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    android.Manifest.permission.BLUETOOTH_CONNECT,
                    android.Manifest.permission.BLUETOOTH_SCAN
            }, 102);
            Toast.makeText(this, "Please allow Bluetooth permission and tap SCAN BT again.", Toast.LENGTH_SHORT).show();
            return;
        }

        final java.util.List<NativeHardwarePrinter.HardwareDeviceInfo> devices = NativeHardwarePrinter.scanBluetoothPrinters(this);
        containerBluetoothList.removeAllViews();

        if (devices.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("No paired Bluetooth printers found. Pair your thermal printer in Android Bluetooth Settings first.");
            tv.setTextColor(0xFF64748B);
            tv.setTextSize(12);
            containerBluetoothList.addView(tv);
            return;
        }

        for (final NativeHardwarePrinter.HardwareDeviceInfo dev : devices) {
            containerBluetoothList.addView(buildNativeDeviceRow(dev, "BT"));
        }
    }

    private void scanUsbAndRender() {
        final java.util.List<NativeHardwarePrinter.HardwareDeviceInfo> devices = NativeHardwarePrinter.scanUsbPrinters(this);
        containerUsbList.removeAllViews();

        if (devices.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("No USB OTG devices detected. Connect printer via OTG cable and tap SCAN USB.");
            tv.setTextColor(0xFF64748B);
            tv.setTextSize(12);
            containerUsbList.addView(tv);
            return;
        }

        for (final NativeHardwarePrinter.HardwareDeviceInfo dev : devices) {
            containerUsbList.addView(buildNativeDeviceRow(dev, dev.hasPermission ? "USB OK" : "USB PERM"));
        }
    }

    private View buildNativeDeviceRow(final NativeHardwarePrinter.HardwareDeviceInfo dev, String badgeText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundColor(0xFFF8FAFC);
        row.setPadding(24, 18, 24, 18);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, 14);
        row.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(dev.name + "  [" + badgeText + "]");
        title.setTextColor(0xFF0F172A);
        title.setTextSize(13);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        row.addView(title);

        TextView sub = new TextView(this);
        sub.setText(dev.address);
        sub.setTextColor(0xFF64748B);
        sub.setTextSize(11);
        row.addView(sub);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, 14, 0, 0);

        final Button btnTest = new Button(this);
        btnTest.setText("TEST PRINT");
        btnTest.setTextSize(11);
        btnTest.setTextColor(0xFFFFFFFF);
        btnTest.setBackgroundColor(0xFF4F46E5);
        btnTest.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runNativeHardwareTestPrint(dev, btnTest);
            }
        });

        final Button btnSave = new Button(this);
        btnSave.setText("SAVE");
        btnSave.setTextSize(11);
        btnSave.setTextColor(0xFFFFFFFF);
        btnSave.setBackgroundColor(0xFF059669);
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        saveLp.setMargins(12, 0, 0, 0);
        btnSave.setLayoutParams(saveLp);
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnSave.setEnabled(false);
                btnSave.setText("SAVING...");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final boolean ok = NativeHardwarePrinter.registerPrinterInLocalServer(currentPort, dev);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (ok) {
                                    btnSave.setText("SAVED ✓");
                                    Toast.makeText(MainActivity.this, "Saved " + dev.name + "!", Toast.LENGTH_SHORT).show();
                                    refreshSavedPrintersNative();
                                } else {
                                    btnSave.setEnabled(true);
                                    btnSave.setText("SAVE");
                                    Toast.makeText(MainActivity.this, "Start Print Service first to save.", Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    }
                }).start();
            }
        });

        actions.addView(btnTest);
        actions.addView(btnSave);
        row.addView(actions);
        return row;
    }

    private void runNativeHardwareTestPrint(final NativeHardwarePrinter.HardwareDeviceInfo dev, final Button btnTest) {
        if (btnTest != null) {
            btnTest.setEnabled(false);
            btnTest.setText("PRINTING...");
        }
        Toast.makeText(this, "Printing to " + dev.name + "...", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] payload = NativeHardwarePrinter.buildEscPosTestReceipt(dev.name, dev.type);
                final String err = "bluetooth".equals(dev.type)
                        ? NativeHardwarePrinter.printBluetoothRaw(dev.btDevice, payload)
                        : NativeHardwarePrinter.printUsbRaw(MainActivity.this, dev.usbDevice, payload);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (btnTest != null) {
                            btnTest.setEnabled(true);
                            btnTest.setText("TEST PRINT");
                        }
                        if (err == null) {
                            appendLog("[NATIVE PRINT OK] " + dev.type.toUpperCase() + " -> " + dev.name);
                            Toast.makeText(MainActivity.this, "Native Test Print Sent!", Toast.LENGTH_SHORT).show();
                        } else {
                            appendLog("[NATIVE PRINT] " + err);
                            Toast.makeText(MainActivity.this, err, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private void refreshSavedPrintersNative() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/printers");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(2000);
                    java.util.Scanner s = new java.util.Scanner(conn.getInputStream()).useDelimiter("\\A");
                    String json = s.hasNext() ? s.next() : "{}";
                    JSONObject obj = new JSONObject(json);
                    final JSONArray printers = obj.optJSONArray("printers");

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            containerSavedPrinters.removeAllViews();
                            if (printers == null || printers.length() == 0) {
                                TextView tv = new TextView(MainActivity.this);
                                tv.setText("No saved printers yet. Save a Bluetooth, USB, or Network printer.");
                                tv.setTextColor(0xFF64748B);
                                tv.setTextSize(12);
                                containerSavedPrinters.addView(tv);
                                return;
                            }
                            for (int i = 0; i < printers.length(); i++) {
                                JSONObject p = printers.optJSONObject(i);
                                if (p == null) continue;
                                final String pid = p.optString("id");
                                final String pname = p.optString("name", pid);
                                final String ptype = p.optString("connection_type", "network");
                                final String phost = p.optString("host", "");
                                final boolean ponline = p.optBoolean("online", false);

                                LinearLayout row = new LinearLayout(MainActivity.this);
                                row.setOrientation(LinearLayout.VERTICAL);
                                row.setBackgroundColor(0xFFF8FAFC);
                                row.setPadding(22, 16, 22, 16);
                                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                                rlp.setMargins(0, 0, 0, 12);
                                row.setLayoutParams(rlp);

                                TextView info = new TextView(MainActivity.this);
                                info.setText(pname + " (" + ptype.toUpperCase() + ")\n" + phost + (ponline ? " • ONLINE" : ""));
                                info.setTextColor(0xFF0F172A);
                                info.setTextSize(12);
                                row.addView(info);

                                LinearLayout btnRow = new LinearLayout(MainActivity.this);
                                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                                btnRow.setPadding(0, 12, 0, 0);

                                final Button btnPrint = new Button(MainActivity.this);
                                btnPrint.setText("TEST PRINT");
                                btnPrint.setTextSize(11);
                                btnPrint.setTextColor(0xFFFFFFFF);
                                btnPrint.setBackgroundColor(0xFF4F46E5);
                                btnPrint.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                                btnPrint.setOnClickListener(new View.OnClickListener() {
                                    @Override
                                    public void onClick(View v) {
                                        btnPrint.setEnabled(false);
                                        btnPrint.setText("PRINTING...");
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                HttpURLConnection pc = null;
                                                try {
                                                    URL pu = new URL("http://127.0.0.1:" + currentPort + "/api/v1/print");
                                                    pc = (HttpURLConnection) pu.openConnection();
                                                    pc.setRequestMethod("POST");
                                                    pc.setRequestProperty("Content-Type", "application/json");
                                                    pc.setConnectTimeout(4000);
                                                    pc.setReadTimeout(8000);
                                                    pc.setDoOutput(true);
                                                    JSONObject b = new JSONObject();
                                                    b.put("printerId", pid);
                                                    b.put("text", "ANDROPRINT NATIVE HUB TEST\nPrinter: " + pname + "\nTime: " + new java.util.Date() + "\nStatus: OK\n\n");
                                                    pc.getOutputStream().write(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                                    final int code = pc.getResponseCode();
                                                    runOnUiThread(() -> {
                                                        btnPrint.setEnabled(true);
                                                        btnPrint.setText("TEST PRINT");
                                                        Toast.makeText(MainActivity.this,
                                                                code < 300 ? "Test print sent to " + pname : "Print failed (" + code + ")",
                                                                Toast.LENGTH_SHORT).show();
                                                    });
                                                } catch (Exception ex) {
                                                    runOnUiThread(() -> {
                                                        btnPrint.setEnabled(true);
                                                        btnPrint.setText("TEST PRINT");
                                                        Toast.makeText(MainActivity.this, ex.getMessage(), Toast.LENGTH_SHORT).show();
                                                    });
                                                } finally {
                                                    if (pc != null) pc.disconnect();
                                                }
                                            }
                                        }).start();
                                    }
                                });
                                btnRow.addView(btnPrint);

                                Button btnDiag = new Button(MainActivity.this);
                                btnDiag.setText("NLM DIAG");
                                btnDiag.setTextSize(11);
                                btnDiag.setTextColor(0xFF0F172A);
                                btnDiag.setBackgroundColor(0xFFE2E8F0);
                                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                                dlp.setMargins(12, 0, 0, 0);
                                btnDiag.setLayoutParams(dlp);
                                btnDiag.setOnClickListener(v -> runNlmDiagnosisNative(pid, pname));
                                btnRow.addView(btnDiag);

                                row.addView(btnRow);
                                containerSavedPrinters.addView(row);
                            }
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            containerSavedPrinters.removeAllViews();
                            TextView tv = new TextView(MainActivity.this);
                            tv.setText("Start Print Service to load saved printers.");
                            tv.setTextColor(0xFF64748B);
                            tv.setTextSize(12);
                            containerSavedPrinters.addView(tv);
                        }
                    });
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private void loadRelayStateNative() {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/status");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(1500);
                java.util.Scanner s = new java.util.Scanner(conn.getInputStream()).useDelimiter("\\A");
                JSONObject st = new JSONObject(s.hasNext() ? s.next() : "{}");
                JSONObject cs = st.optJSONObject("cloudSocket");
                final String status = cs != null ? cs.optString("status", "disconnected").toUpperCase() : "DISCONNECTED";
                final String sockUrl = cs != null ? cs.optString("url", "") : "";
                runOnUiThread(() -> {
                    if (sockUrl != null && !sockUrl.isEmpty() && etRelaySocketUrl.getText().toString().isEmpty()) {
                        etRelaySocketUrl.setText(sockUrl);
                    }
                    tvRelayBadge.setText(status);
                    if ("CONNECTED".equals(status)) {
                        tvRelayBadge.setBackgroundColor(0xFFDCFCE7);
                        tvRelayBadge.setTextColor(0xFF15803D);
                    } else {
                        tvRelayBadge.setBackgroundColor(0xFFF1F5F9);
                        tvRelayBadge.setTextColor(0xFF475569);
                    }
                });
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private void connectCloudRelayNative() {
        final String pairCode = etRelayPairCode.getText().toString().trim();
        final String socketUrl = etRelaySocketUrl.getText().toString().trim();
        if (socketUrl.isEmpty()) {
            Toast.makeText(this, "Enter Backend Socket URL (wss://...)", Toast.LENGTH_SHORT).show();
            return;
        }
        btnConnectRelay.setEnabled(false);
        btnConnectRelay.setText("CONNECTING...");
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/settings");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                JSONObject body = new JSONObject();
                body.put("backendSocketEnabled", true);
                body.put("backendSocketUrl", socketUrl);
                body.put("backendPairCode", pairCode);
                conn.getOutputStream().write(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                final int code = conn.getResponseCode();
                Thread.sleep(1000);
                runOnUiThread(() -> {
                    btnConnectRelay.setEnabled(true);
                    btnConnectRelay.setText("CONNECT CLOUD RELAY");
                    if (code < 300) {
                        Toast.makeText(MainActivity.this, "Cloud Relay updated!", Toast.LENGTH_SHORT).show();
                        loadRelayStateNative();
                    } else {
                        Toast.makeText(MainActivity.this, "Failed (" + code + ")", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    btnConnectRelay.setEnabled(true);
                    btnConnectRelay.setText("CONNECT CLOUD RELAY");
                    Toast.makeText(MainActivity.this, "Start Print Service first.", Toast.LENGTH_SHORT).show();
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private void showAddLanPrinterDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 12);

        final EditText etName = new EditText(this);
        etName.setHint("Printer Name (e.g. Kitchen Printer)");
        final EditText etIp = new EditText(this);
        etIp.setHint("Printer IP (e.g. 192.168.1.102)");
        final EditText etPort = new EditText(this);
        etPort.setHint("Port (default 9100)");
        etPort.setText("9100");
        box.addView(etName);
        box.addView(etIp);
        box.addView(etPort);

        new AlertDialog.Builder(this)
                .setTitle("Add Network (LAN) Printer")
                .setView(box)
                .setPositiveButton("SAVE", (d, w) -> {
                    final String name = etName.getText().toString().trim();
                    final String ip = etIp.getText().toString().trim();
                    final String portStr = etPort.getText().toString().trim();
                    if (ip.isEmpty()) {
                        Toast.makeText(this, "Printer IP is required", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new Thread(() -> {
                        try {
                            URL u = new URL("http://127.0.0.1:" + currentPort + "/api/v1/printers");
                            HttpURLConnection c = (HttpURLConnection) u.openConnection();
                            c.setRequestMethod("POST");
                            c.setRequestProperty("Content-Type", "application/json");
                            c.setDoOutput(true);
                            JSONObject b = new JSONObject();
                            b.put("id", "lan_" + ip.replace(".", "_"));
                            b.put("name", name.isEmpty() ? ip : name);
                            b.put("connection_type", "network");
                            b.put("host", ip);
                            b.put("port", portStr.isEmpty() ? 9100 : Integer.parseInt(portStr));
                            b.put("role", "CASHIER");
                            c.getOutputStream().write(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            final int code = c.getResponseCode();
                            runOnUiThread(() -> {
                                if (code < 300) {
                                    Toast.makeText(MainActivity.this, "LAN Printer saved!", Toast.LENGTH_SHORT).show();
                                    refreshSavedPrintersNative();
                                } else {
                                    Toast.makeText(MainActivity.this, "Save failed (" + code + ")", Toast.LENGTH_SHORT).show();
                                }
                            });
                        } catch (Exception ex) {
                            runOnUiThread(() -> Toast.makeText(MainActivity.this, "Start Print Service first.", Toast.LENGTH_SHORT).show());
                        }
                    }).start();
                })
                .setNegativeButton("CANCEL", null)
                .show();
    }

    private void runNlmDiagnosisNative(final String printerId, final String printerName) {
        Toast.makeText(this, "Running NLM Diagnosis on " + printerName + "...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/diagnostics/printer/" + Uri.encode(printerId));
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(4000);
                java.util.Scanner s = new java.util.Scanner(conn.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                String status = res.optString("status", "UNKNOWN");
                JSONObject diag = res.optJSONObject("diagnosis");
                String title = diag != null ? diag.optString("title", status) : status;
                String cause = diag != null ? diag.optString("possibleCause", "") : "";
                String fix = diag != null ? diag.optString("recommendedAction", "") : "";
                final String msg = "Status: " + status + "\n\n" + title
                        + (cause.isEmpty() ? "" : "\n\nCause: " + cause)
                        + (fix.isEmpty() ? "" : "\n\nFix: " + fix);
                runOnUiThread(() -> new AlertDialog.Builder(MainActivity.this)
                        .setTitle("NLM Diagnosis: " + printerName)
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "NLM error: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private void scanLanPrintersNative() {
        btnScanLan.setEnabled(false);
        btnScanLan.setText("SCANNING...");
        Toast.makeText(this, "Scanning LAN subnets (9100/631/515)...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/printers/discover");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.getOutputStream().write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                java.util.Scanner s = new java.util.Scanner(conn.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                final JSONArray found = res.optJSONArray("printers");
                runOnUiThread(() -> {
                    btnScanLan.setEnabled(true);
                    btnScanLan.setText("SCAN LAN");
                    if (found == null || found.length() == 0) {
                        Toast.makeText(MainActivity.this, "No LAN printers found on subnet.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    containerSavedPrinters.removeAllViews();
                    for (int i = 0; i < found.length(); i++) {
                        JSONObject p = found.optJSONObject(i);
                        if (p == null) continue;
                        final String ip = p.optString("ip");
                        final int port = p.optInt("port", 9100);
                        final String proto = p.optString("protocol", "ESC/POS");

                        LinearLayout row = new LinearLayout(MainActivity.this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        row.setBackgroundColor(0xFFF0FDF4);
                        row.setPadding(20, 14, 20, 14);
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        rlp.setMargins(0, 0, 0, 10);
                        row.setLayoutParams(rlp);

                        TextView tv = new TextView(MainActivity.this);
                        tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                        tv.setText(ip + ":" + port + " (" + proto + ")");
                        tv.setTextColor(0xFF0F172A);
                        tv.setTextSize(12);
                        row.addView(tv);

                        Button btnSave = new Button(MainActivity.this);
                        btnSave.setText("SAVE");
                        btnSave.setTextSize(10);
                        btnSave.setTextColor(0xFFFFFFFF);
                        btnSave.setBackgroundColor(0xFF059669);
                        btnSave.setOnClickListener(v -> {
                            new Thread(() -> {
                                try {
                                    URL pu = new URL("http://127.0.0.1:" + currentPort + "/api/v1/printers");
                                    HttpURLConnection pc = (HttpURLConnection) pu.openConnection();
                                    pc.setRequestMethod("POST");
                                    pc.setRequestProperty("Content-Type", "application/json");
                                    pc.setDoOutput(true);
                                    JSONObject b = new JSONObject();
                                    b.put("id", "lan_" + ip.replace(".", "_"));
                                    b.put("name", "LAN Printer " + ip);
                                    b.put("connection_type", "network");
                                    b.put("host", ip);
                                    b.put("port", port);
                                    b.put("role", "CASHIER");
                                    pc.getOutputStream().write(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                    pc.getResponseCode();
                                    runOnUiThread(() -> {
                                        Toast.makeText(MainActivity.this, "Saved " + ip, Toast.LENGTH_SHORT).show();
                                        refreshSavedPrintersNative();
                                    });
                                } catch (Exception ignored) {}
                            }).start();
                        });
                        row.addView(btnSave);
                        containerSavedPrinters.addView(row);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    btnScanLan.setEnabled(true);
                    btnScanLan.setText("SCAN LAN");
                    Toast.makeText(MainActivity.this, "Start Print Service first.", Toast.LENGTH_SHORT).show();
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private void refreshJobsNative() {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/jobs?limit=15");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(2000);
                java.util.Scanner s = new java.util.Scanner(conn.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                final JSONArray jobs = res.optJSONArray("jobs");
                runOnUiThread(() -> {
                    containerNativeJobs.removeAllViews();
                    if (jobs == null || jobs.length() == 0) {
                        TextView tv = new TextView(MainActivity.this);
                        tv.setText("No print jobs recorded yet.");
                        tv.setTextColor(0xFF64748B);
                        tv.setTextSize(12);
                        containerNativeJobs.addView(tv);
                        return;
                    }
                    for (int i = 0; i < jobs.length(); i++) {
                        JSONObject j = jobs.optJSONObject(i);
                        if (j == null) continue;
                        TextView tv = new TextView(MainActivity.this);
                        tv.setBackgroundColor(0xFFF8FAFC);
                        tv.setPadding(18, 12, 18, 12);
                        tv.setText(j.optString("job_id") + " • " + j.optString("status") + "\nPrinter: " + j.optString("printer_id") + " (" + j.optString("document_type") + ")");
                        tv.setTextColor(0xFF0F172A);
                        tv.setTextSize(11);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        lp.setMargins(0, 0, 0, 8);
                        tv.setLayoutParams(lp);
                        containerNativeJobs.addView(tv);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Start Print Service to view jobs.", Toast.LENGTH_SHORT).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private void clearJobsNative() {
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/jobs/clear");
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setRequestMethod("POST");
                c.getResponseCode();
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Print history cleared.", Toast.LENGTH_SHORT).show();
                    refreshJobsNative();
                });
            } catch (Exception ignored) {}
        }).start();
    }

    private void generatePairCodeNative() {
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/pair/start");
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.getOutputStream().write("{\"ttlSeconds\":300}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                java.util.Scanner s = new java.util.Scanner(c.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                final String code = res.optString("code", "");
                final String uri = res.optString("uri", "");
                runOnUiThread(() -> {
                    tvGeneratedPairCode.setVisibility(View.VISIBLE);
                    tvGeneratedPairCode.setText("One-Time Pair Code: " + code + "\nURI: " + uri + "\n(Valid for 5 minutes)");
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Start Print Service first.", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void refreshClientsNative() {
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/clients");
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                java.util.Scanner s = new java.util.Scanner(c.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                final JSONArray clients = res.optJSONArray("clients");
                runOnUiThread(() -> {
                    containerNativeClients.removeAllViews();
                    if (clients == null || clients.length() == 0) {
                        TextView tv = new TextView(MainActivity.this);
                        tv.setText("No paired POS clients yet.");
                        tv.setTextColor(0xFF64748B);
                        tv.setTextSize(12);
                        containerNativeClients.addView(tv);
                        return;
                    }
                    for (int i = 0; i < clients.length(); i++) {
                        JSONObject cl = clients.optJSONObject(i);
                        if (cl == null) continue;
                        final String cid = cl.optString("id");
                        final boolean revoked = cl.optBoolean("revoked", false);

                        LinearLayout row = new LinearLayout(MainActivity.this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        row.setBackgroundColor(0xFFF8FAFC);
                        row.setPadding(18, 12, 18, 12);
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        rlp.setMargins(0, 0, 0, 8);
                        row.setLayoutParams(rlp);

                        TextView tv = new TextView(MainActivity.this);
                        tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                        tv.setText(cl.optString("name", cid) + " (" + cid + ")" + (revoked ? " [REVOKED]" : " [ACTIVE]"));
                        tv.setTextColor(0xFF0F172A);
                        tv.setTextSize(12);
                        row.addView(tv);

                        if (!revoked) {
                            Button btnRevoke = new Button(MainActivity.this);
                            btnRevoke.setText("REVOKE");
                            btnRevoke.setTextSize(10);
                            btnRevoke.setTextColor(0xFFDC2626);
                            btnRevoke.setBackgroundColor(0xFFFEE2E2);
                            btnRevoke.setOnClickListener(v -> new Thread(() -> {
                                try {
                                    URL ru = new URL("http://127.0.0.1:" + currentPort + "/api/v1/clients/" + Uri.encode(cid) + "/revoke");
                                    HttpURLConnection rc = (HttpURLConnection) ru.openConnection();
                                    rc.setRequestMethod("POST");
                                    rc.getResponseCode();
                                    runOnUiThread(this::refreshClientsNative);
                                } catch (Exception ignored) {}
                            }).start());
                            row.addView(btnRevoke);
                        }
                        containerNativeClients.addView(row);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Start Print Service to view clients.", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void refreshVirtualLabNative() {
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/virtual-printers");
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                java.util.Scanner s = new java.util.Scanner(c.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                final JSONArray vps = res.optJSONArray("printers");
                runOnUiThread(() -> {
                    containerNativeVirtual.removeAllViews();
                    if (vps == null || vps.length() == 0) return;
                    for (int i = 0; i < vps.length(); i++) {
                        JSONObject vp = vps.optJSONObject(i);
                        if (vp == null) continue;
                        final String vpid = vp.optString("id");
                        final String state = vp.optString("simulatedState", "ONLINE");

                        LinearLayout row = new LinearLayout(MainActivity.this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        row.setBackgroundColor(0xFFF8FAFC);
                        row.setPadding(18, 12, 18, 12);
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        rlp.setMargins(0, 0, 0, 8);
                        row.setLayoutParams(rlp);

                        TextView tv = new TextView(MainActivity.this);
                        tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                        tv.setText(vpid + " (" + vp.optInt("paper_width", 80) + "mm)\nState: " + state + " • Previews: " + vp.optInt("previewCount", 0));
                        tv.setTextColor(0xFF0F172A);
                        tv.setTextSize(11);
                        row.addView(tv);

                        Button btnTestVp = new Button(MainActivity.this);
                        btnTestVp.setText("TEST");
                        btnTestVp.setTextSize(10);
                        btnTestVp.setTextColor(0xFFFFFFFF);
                        btnTestVp.setBackgroundColor(0xFF4F46E5);
                        btnTestVp.setOnClickListener(v -> new Thread(() -> {
                            try {
                                URL pu = new URL("http://127.0.0.1:" + currentPort + "/api/v1/print");
                                HttpURLConnection pc = (HttpURLConnection) pu.openConnection();
                                pc.setRequestMethod("POST");
                                pc.setRequestProperty("Content-Type", "application/json");
                                pc.setDoOutput(true);
                                JSONObject b = new JSONObject();
                                b.put("printerId", vpid);
                                b.put("text", "VIRTUAL LAB RECEIPT\nTarget: " + vpid + "\nTime: " + new java.util.Date());
                                pc.getOutputStream().write(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                java.util.Scanner ps = new java.util.Scanner(pc.getInputStream()).useDelimiter("\\A");
                                JSONObject pr = new JSONObject(ps.hasNext() ? ps.next() : "{}");
                                JSONObject rObj = pr.optJSONObject("result");
                                final String preview = rObj != null ? rObj.optString("previewText", pr.toString()) : pr.toString();
                                runOnUiThread(() -> {
                                    new AlertDialog.Builder(MainActivity.this)
                                            .setTitle("Virtual Receipt: " + vpid)
                                            .setMessage(preview)
                                            .setPositiveButton("OK", null)
                                            .show();
                                    refreshVirtualLabNative();
                                });
                            } catch (Exception ex) {
                                runOnUiThread(() -> Toast.makeText(MainActivity.this, ex.getMessage(), Toast.LENGTH_SHORT).show());
                            }
                        }).start());
                        row.addView(btnTestVp);
                        containerNativeVirtual.addView(row);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Start Print Service to load Virtual Lab.", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void loadNativeProtocolSettings() {
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/settings");
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(1500);
                java.util.Scanner s = new java.util.Scanner(c.getInputStream()).useDelimiter("\\A");
                JSONObject res = new JSONObject(s.hasNext() ? s.next() : "{}");
                JSONObject st = res.optJSONObject("settings");
                if (st != null) {
                    runOnUiThread(() -> {
                        swUseSsl.setChecked(st.optBoolean("useSsl", false));
                        swCustomProtocol.setChecked(st.optBoolean("enableCustomProtocol", false));
                        swMdns.setChecked(st.optBoolean("enableMdns", true));
                    });
                }
            } catch (Exception ignored) {}
        }).start();
    }

    private void saveNativeProtocolSettings() {
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + currentPort + "/api/v1/settings");
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                JSONObject b = new JSONObject();
                b.put("useSsl", swUseSsl.isChecked());
                b.put("enableCustomProtocol", swCustomProtocol.isChecked());
                b.put("enableMdns", swMdns.isChecked());
                c.getOutputStream().write(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                c.getResponseCode();
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Protocol settings saved! Restart service if SSL changed.", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Start Print Service first.", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (webView.getVisibility() == View.VISIBLE) {
            if (webView.canGoBack()) {
                webView.goBack();
            } else {
                switchToTab(true);
            }
        } else {
            super.onBackPressed();
        }
    }
}
