package com.arclight003.rc

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Native Android Classic Bluetooth SPP (HC-05 / HC-06) Bridge for ArcLight003.
 * Sends 9600-8N1 ASCII commands matching AL003 STM32 USART2 firmware.
 */
class BluetoothBridge(
    private val context: Context,
    private val webView: WebView
) {
    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val btAdapter: BluetoothAdapter? = btManager?.adapter

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var outStream: OutputStream? = null
    @Volatile private var inStream: InputStream? = null
    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    @JavascriptInterface
    fun getPairedDevices(): String {
        val arr = JSONArray()
        val bonded = btAdapter?.bondedDevices ?: emptySet()
        for (dev in bonded) {
            val obj = JSONObject()
            obj.put("name", dev.name ?: "Bluetooth Device")
            obj.put("address", dev.address ?: "")
            arr.put(obj)
        }
        return arr.toString()
    }

    @SuppressLint("MissingPermission")
    @JavascriptInterface
    fun connectSpp(address: String, displayName: String) {
        ioExecutor.execute {
            closeQuietly()
            try {
                val adapter = btAdapter ?: throw IOException("设备无蓝牙模块")
                if (!adapter.isEnabled) throw IOException("请先在系统设置中打开蓝牙")
                adapter.cancelDiscovery()

                val device = adapter.getRemoteDevice(address)
                val sock = device.createRfcommSocketToServiceRecord(SPP_UUID)
                sock.connect()

                socket = sock
                outStream = sock.outputStream
                inStream = sock.inputStream
                running = true

                notifyJs("window.onNativeBtConnected(${JSONObject.quote(displayName)}, 'SPP')")
                startReadLoop()
            } catch (e: Exception) {
                closeQuietly()
                notifyJs("window.onNativeBtDisconnected(${JSONObject.quote("连接失败: " + (e.message ?: "请确认 HC-05 已上电"))})")
            }
        }
    }

    @JavascriptInterface
    fun send(text: String) {
        ioExecutor.execute {
            try {
                outStream?.write(text.toByteArray(Charsets.US_ASCII))
                outStream?.flush()
            } catch (e: Exception) {
                closeQuietly()
                notifyJs("window.onNativeBtDisconnected('连接已中断')")
            }
        }
    }

    @JavascriptInterface
    fun disconnect() {
        ioExecutor.execute {
            closeQuietly()
            notifyJs("window.onNativeBtDisconnected('已手动断开')")
        }
    }

    private fun startReadLoop() {
        Thread {
            val buf = ByteArray(128)
            while (running) {
                try {
                    val n = inStream?.read(buf) ?: -1
                    if (n > 0) {
                        val rx = String(buf, 0, n, Charsets.US_ASCII)
                        notifyJs("window.onNativeBtRx(${JSONObject.quote(rx)})")
                    } else if (n < 0) {
                        break
                    }
                } catch (_: Exception) {
                    break
                }
            }
            if (running) {
                closeQuietly()
                notifyJs("window.onNativeBtDisconnected('蓝牙连接已断开')")
            }
        }.start()
    }

    private fun closeQuietly() {
        running = false
        try { inStream?.close() } catch (_: Exception) {}
        try { outStream?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        inStream = null
        outStream = null
        socket = null
    }

    private fun notifyJs(js: String) {
        mainHandler.post {
            webView.evaluateJavascript(js, null)
        }
    }
}
