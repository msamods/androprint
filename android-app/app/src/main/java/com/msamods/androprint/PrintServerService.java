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

        // 3. Start Node.js Engine + Native BT/USB HTTP Bridge
        startNodePrintEngine();
        startNativeBridgeServer();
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

    private java.net.ServerSocket nativeBridgeSocket;

    private void startNativeBridgeServer() {
        new Thread(() -> {
            try {
                nativeBridgeSocket = new java.net.ServerSocket(38999, 10, java.net.InetAddress.getByName("127.0.0.1"));
                while (!nativeBridgeSocket.isClosed()) {
                    final java.net.Socket client = nativeBridgeSocket.accept();
                    new Thread(() -> handleNativeBridgeClient(client)).start();
                }
            } catch (Throwable t) {
                Log.w(TAG, "Native bridge stopped: " + t.getMessage());
            }
        }, "NativeHardwareBridge").start();
    }

    private void handleNativeBridgeClient(java.net.Socket client) {
        try {
            java.io.InputStream is = client.getInputStream();
            java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8));
            String line;
            int contentLength = 0;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    contentLength = Integer.parseInt(line.substring(15).trim());
                }
            }
            char[] buf = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int r = reader.read(buf, read, contentLength - read);
                if (r < 0) break;
                read += r;
            }
            org.json.JSONObject req = new org.json.JSONObject(new String(buf, 0, read));
            String connType = req.optString("connectionType", "");
            String address = req.optString("address", "");
            String text = req.optString("text", "");

            byte[] esc = buildRawEscPosFromText(text);
            String err = "Unknown hardware type";
            if ("bluetooth".equalsIgnoreCase(connType)) {
                android.bluetooth.BluetoothAdapter adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
                if (adapter == null) err = "Bluetooth unavailable";
                else err = NativeHardwarePrinter.printBluetoothRaw(adapter.getRemoteDevice(address), esc);
            } else if ("usb".equalsIgnoreCase(connType)) {
                java.util.List<NativeHardwarePrinter.HardwareDeviceInfo> usbs = NativeHardwarePrinter.scanUsbPrinters(this);
                android.hardware.usb.UsbDevice target = null;
                for (NativeHardwarePrinter.HardwareDeviceInfo u : usbs) {
                    if (address.equals(u.address) || address.isEmpty()) { target = u.usbDevice; break; }
                }
                err = target == null ? "USB printer not connected" : NativeHardwarePrinter.printUsbRaw(this, target, esc);
            }

            org.json.JSONObject resp = new org.json.JSONObject();
            resp.put("success", err == null);
            if (err != null) resp.put("error", err);
            byte[] respBytes = resp.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String headers = "HTTP/1.1 " + (err == null ? "200 OK" : "500 Error") + "\r\nContent-Type: application/json\r\nContent-Length: " + respBytes.length + "\r\n\r\n";
            java.io.OutputStream os = client.getOutputStream();
            os.write(headers.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            os.write(respBytes);
            os.flush();
        } catch (Throwable ignored) {
        } finally {
            try { client.close(); } catch (Throwable ignored) {}
        }
    }

    private byte[] buildRawEscPosFromText(String text) {
        byte[] body = (text + "\n\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] init = new byte[]{0x1B, 0x40};
        byte[] cut = new byte[]{0x1D, 0x56, 0x42, 0x00};
        byte[] out = new byte[init.length + body.length + cut.length];
        System.arraycopy(init, 0, out, 0, init.length);
        System.arraycopy(body, 0, out, init.length, body.length);
        System.arraycopy(cut, 0, out, init.length + body.length, cut.length);
        return out;
    }

    @Override
    public void onDestroy() {
        if (nativeBridgeSocket != null) {
            try { nativeBridgeSocket.close(); } catch (Throwable ignored) {}
        }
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
