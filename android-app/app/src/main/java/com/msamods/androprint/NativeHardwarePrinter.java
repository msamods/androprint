package com.msamods.androprint;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Native Android Hardware Printer Engine for Bluetooth SPP & USB OTG ESC/POS.
 * Handles direct hardware printing that Web browsers cannot perform.
 */
public class NativeHardwarePrinter {

    public static final String ACTION_USB_PERMISSION = "com.msamods.androprint.USB_PERMISSION";
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final Object BT_LOCK = new Object();
    private static final Object USB_LOCK = new Object();

    public static class HardwareDeviceInfo {
        public String id;
        public String name;
        public String type; // "bluetooth" | "usb"
        public String address;
        public boolean hasPermission;
        public UsbDevice usbDevice;
        public BluetoothDevice btDevice;
    }

    @SuppressLint("MissingPermission")
    public static List<HardwareDeviceInfo> scanBluetoothPrinters(Context ctx) {
        List<HardwareDeviceInfo> list = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) return list;

        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null) return list;

        for (BluetoothDevice dev : bonded) {
            HardwareDeviceInfo info = new HardwareDeviceInfo();
            info.type = "bluetooth";
            info.btDevice = dev;
            info.address = dev.getAddress();
            info.name = (dev.getName() != null && !dev.getName().isEmpty()) ? dev.getName() : dev.getAddress();
            info.id = "bt_" + dev.getAddress().replace(":", "").toLowerCase();
            info.hasPermission = true;
            list.add(info);
        }
        return list;
    }

    public static List<HardwareDeviceInfo> scanUsbPrinters(Context ctx) {
        List<HardwareDeviceInfo> list = new ArrayList<>();
        UsbManager usbManager = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (usbManager == null) return list;

        HashMap<String, UsbDevice> deviceMap = usbManager.getDeviceList();
        if (deviceMap == null) return list;

        for (UsbDevice dev : deviceMap.values()) {
            HardwareDeviceInfo info = new HardwareDeviceInfo();
            info.type = "usb";
            info.usbDevice = dev;
            info.address = dev.getDeviceName();
            String label = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && dev.getProductName() != null)
                    ? dev.getProductName()
                    : ("USB Device " + dev.getVendorId() + ":" + dev.getProductId());
            info.name = label;
            info.id = "usb_" + dev.getVendorId() + "_" + dev.getProductId();
            info.hasPermission = usbManager.hasPermission(dev);
            list.add(info);
        }
        return list;
    }

    public static void requestUsbPermission(Context ctx, UsbDevice device) {
        UsbManager usbManager = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (usbManager == null || device == null) return;
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, new Intent(ACTION_USB_PERMISSION), flags);
        usbManager.requestPermission(device, pi);
    }

    public static byte[] buildEscPosTestReceipt(String printerName, String transport) {
        StringBuilder sb = new StringBuilder();
        sb.append("================================\n");
        sb.append("     ANDROPRINT NATIVE TEST     \n");
        sb.append("================================\n");
        sb.append("Printer   : ").append(printerName).append("\n");
        sb.append("Transport : ").append(transport.toUpperCase()).append("\n");
        sb.append("Status    : HARDWARE OK\n");
        sb.append("================================\n\n\n\n");

        byte[] textBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] init = new byte[]{0x1B, 0x40}; // ESC @
        byte[] cut = new byte[]{0x1D, 0x56, 0x42, 0x00}; // GS V B 0

        byte[] out = new byte[init.length + textBytes.length + cut.length];
        System.arraycopy(init, 0, out, 0, init.length);
        System.arraycopy(textBytes, 0, out, init.length, textBytes.length);
        System.arraycopy(cut, 0, out, init.length + textBytes.length, cut.length);
        return out;
    }

    @SuppressLint("MissingPermission")
    public static String printBluetoothRaw(BluetoothDevice device, byte[] escPosBytes) {
        if (device == null) return "Bluetooth device is null";
        synchronized (BT_LOCK) {
            BluetoothSocket socket = null;
            OutputStream os = null;
            try {
                try {
                    socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                    socket.connect();
                } catch (Exception primaryEx) {
                    if (socket != null) {
                        try { socket.close(); } catch (Exception ignored) {}
                    }
                    try {
                        socket = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                        socket.connect();
                    } catch (Exception insecureEx) {
                        if (socket != null) {
                            try { socket.close(); } catch (Exception ignored) {}
                        }
                        // Fallback RFCOMM channel 1 reflection for thermal printers
                        socket = (BluetoothSocket) device.getClass()
                                .getMethod("createRfcommSocket", int.class)
                                .invoke(device, 1);
                        socket.connect();
                    }
                }
                os = socket.getOutputStream();
                os.write(escPosBytes);
                os.flush();
                Thread.sleep(600);
                return null; // null = success
            } catch (Exception e) {
                return "BT Print Error: " + e.getMessage();
            } finally {
                if (os != null) {
                    try { os.close(); } catch (Exception ignored) {}
                }
                if (socket != null) {
                    try { socket.close(); } catch (Exception ignored) {}
                }
                try { Thread.sleep(250); } catch (Exception ignored) {}
            }
        }
    }

    public static String printUsbRaw(Context ctx, UsbDevice device, byte[] escPosBytes) {
        if (device == null) return "USB device is null";
        synchronized (USB_LOCK) {
            UsbManager usbManager = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
            if (usbManager == null) return "UsbManager unavailable";
            if (!usbManager.hasPermission(device)) {
                requestUsbPermission(ctx, device);
                return "USB permission requested. Tap allow and try again.";
            }

            UsbInterface targetIf = null;
            UsbEndpoint targetEp = null;

            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface intf = device.getInterface(i);
                for (int j = 0; j < intf.getEndpointCount(); j++) {
                    UsbEndpoint ep = intf.getEndpoint(j);
                    if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                        ep.getDirection() == UsbConstants.USB_DIR_OUT) {
                        targetIf = intf;
                        targetEp = ep;
                        break;
                    }
                }
                if (targetEp != null) break;
            }

            if (targetIf == null || targetEp == null) {
                return "No USB Bulk-OUT endpoint found on device";
            }

            UsbDeviceConnection conn = usbManager.openDevice(device);
            if (conn == null) return "Could not open USB connection";
            try {
                if (!conn.claimInterface(targetIf, true)) {
                    return "Failed to claim USB interface";
                }
                int sent = conn.bulkTransfer(targetEp, escPosBytes, escPosBytes.length, 4000);
                if (sent < 0) return "USB bulkTransfer failed (" + sent + ")";
                return null; // success
            } finally {
                try { conn.releaseInterface(targetIf); } catch (Exception ignored) {}
                try { conn.close(); } catch (Exception ignored) {}
            }
        }
    }

    public static boolean registerPrinterInLocalServer(int port, HardwareDeviceInfo info) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:" + port + "/api/v1/printers");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            conn.setConnectTimeout(3000);

            JSONObject body = new JSONObject();
            body.put("id", info.id);
            body.put("name", info.name);
            body.put("connection_type", info.type);
            body.put("host", info.address);
            body.put("role", "CASHIER");
            body.put("paper_width", 80);
            body.put("enabled", true);

            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
