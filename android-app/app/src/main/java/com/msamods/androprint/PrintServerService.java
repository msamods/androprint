package com.msamods.androprint;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;
import androidx.core.app.NotificationCompat;

import java.io.File;

/**
 * Foreground Service that keeps AndroPrint Node.js print daemon
 * alive in the background without being killed by Android battery optimization.
 * Developed By : MSA MODS x WhatYouWantKerala
 */
public class PrintServerService extends Service {

    private static final String TAG = "AndroPrint::Service";
    private static final String CHANNEL_ID = "AndroPrintServiceChannel";
    private static final int NOTIFICATION_ID = 8921;

    private PowerManager.WakeLock wakeLock;
    private Thread nodeThread;
    private Process nodeProcess;
    private static boolean isRunning = false;

    public static boolean isServerRunning(Context context) {
        if (context != null) {
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    java.util.List<android.app.ActivityManager.RunningAppProcessInfo> list = am.getRunningAppProcesses();
                    if (list != null) {
                        String target = context.getPackageName() + ":server";
                        for (android.app.ActivityManager.RunningAppProcessInfo info : list) {
                            if (target.equals(info.processName)) {
                                return true;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return isRunning;
    }

    public static boolean isServerRunning() {
        return isRunning;
    }

    @Override
    public void onCreate() {
        super.onCreate();

        try {
            getSharedPreferences("server_state", Context.MODE_PRIVATE).edit().putBoolean("is_running", true).apply();
        } catch (Throwable ignored) {}

        // 1. Create notification channel and start foreground IMMEDIATELY to satisfy Android O-14 requirements
        createNotificationChannel();
        startForegroundNotification();

        // 2. Acquire WakeLock so printing never sleeps
        try {
            PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (powerManager != null) {
                wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AndroPrint::PrintServerWakelock");
                wakeLock.acquire();
                Log.i(TAG, "Android CPU WakeLock acquired for 24/7 printing");
            }
        } catch (Throwable t) {
            Log.w(TAG, "WakeLock acquire warning: " + t.getMessage());
        }

        // 3. Start Node.js Engine
        startNodePrintEngine();
        isRunning = true;
    }

    private int readConfiguredPort() {
        try {
            File projectDir = NodeProjectManager.getProjectDir(this);
            File envFile = new File(projectDir, ".env");
            if (envFile.exists()) {
                java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(envFile));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.trim().startsWith("PORT=")) {
                        int p = Integer.parseInt(line.trim().substring(5).trim());
                        if (p >= 1024 && p <= 65535) {
                            reader.close();
                            return p;
                        }
                    }
                }
                reader.close();
            }
        } catch (Throwable ignored) {}
        return 3005;
    }

    private void startForegroundNotification() {
        try {
            Intent notificationIntent = new Intent(this, MainActivity.class);
            PendingIntent pendingIntent = PendingIntent.getActivity(
                    this, 0, notificationIntent,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0
            );

            android.graphics.Bitmap largeLogo = null;
            try {
                largeLogo = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.app_logo);
            } catch (Throwable ignored) {}

            int activePort = readConfiguredPort();
            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle("AndroPrint Active (24/7 Daemon)")
                    .setContentText("ESC/POS Thermal Print Gateway running on Port " + activePort)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentIntent(pendingIntent)
                    .setOngoing(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH);

            if (largeLogo != null) {
                builder.setLargeIcon(largeLogo);
            }

            Notification notification = builder.build();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC | ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                startForeground(NOTIFICATION_ID, notification, type);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            Log.i(TAG, "Foreground notification started successfully");
        } catch (Throwable e) {
            Log.e(TAG, "Failed to start foreground notification", e);
        }
    }

    private void startNodePrintEngine() {
        nodeThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // Extract project files if needed
                    NodeProjectManager.ensureProjectExtracted(getApplicationContext());
                    File projectDir = NodeProjectManager.getProjectDir(getApplicationContext());
                    File serverJs = new File(projectDir, "server.js");

                    Log.i(TAG, "Starting AndroPrint Gateway from: " + serverJs.getAbsolutePath());

                    // Check if JNI native library libnode.so is loaded
                    if (NodeRunner.isLoaded()) {
                        Log.i(TAG, "Executing via libnode.so Native JNI runtime");
                        NodeRunner.startNodeWithArguments(new String[]{
                                "node",
                                serverJs.getAbsolutePath()
                        }, projectDir.getAbsolutePath());
                    } else {
                        // Fallback: Check if embedded node binary exists in bin/node
                        File nodeBin = new File(projectDir, "bin/node");
                        if (!nodeBin.exists()) {
                            nodeBin = new File(getFilesDir(), "node");
                        }

                        if (nodeBin.exists()) {
                            nodeBin.setExecutable(true);
                            Log.i(TAG, "Executing via standalone binary: " + nodeBin.getAbsolutePath());
                            ProcessBuilder pb = new ProcessBuilder(nodeBin.getAbsolutePath(), serverJs.getAbsolutePath());
                            pb.directory(projectDir);
                            nodeProcess = pb.start();
                            nodeProcess.waitFor();
                        } else {
                            Log.w(TAG, "Embedded Node runtime pending. Termux or remote node fallback active.");
                        }
                    }
                } catch (Throwable e) {
                    Log.e(TAG, "Error in Node print engine thread", e);
                }
            }
        }, "AndroPrintNodeEngineThread");

        nodeThread.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean manualStop = false;
        try {
            manualStop = getSharedPreferences("server_state", Context.MODE_PRIVATE).getBoolean("manual_stop", false);
        } catch (Throwable ignored) {}
        if (manualStop && intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundNotification();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isRunning = false;

        try {
            getSharedPreferences("server_state", Context.MODE_PRIVATE).edit().putBoolean("is_running", false).commit();
        } catch (Throwable ignored) {}

        if (nodeProcess != null) {
            try {
                nodeProcess.destroy();
            } catch (Exception ignored) {}
        }

        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
                Log.i(TAG, "WakeLock released");
            } catch (Throwable ignored) {}
        }

        Log.i(TAG, "PrintServerService stopped. Terminating isolated :server process cleanly for fresh V8 re-initialization.");
        // Terminate the isolated :server process so that when restarted, a fresh process is created with brand new V8 state
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel serviceChannel = new NotificationChannel(
                    CHANNEL_ID,
                    "AndroPrint Server Background Channel",
                    NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(serviceChannel);
            }
        }
    }
}
