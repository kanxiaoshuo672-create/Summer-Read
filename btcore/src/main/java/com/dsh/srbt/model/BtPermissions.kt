package com.dsh.srbt.model

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

object BtPermissions {
    fun requiredForScan(context: Context): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list += Manifest.permission.BLUETOOTH_SCAN
            list += Manifest.permission.BLUETOOTH_CONNECT
            list += Manifest.permission.BLUETOOTH_ADVERTISE
        } else {
            list += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return list.toTypedArray()
    }

    fun requiredForNotifications(context: Context): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyArray()
        }

    fun requiredForConnect(context: Context): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        emptyArray()
    }

    fun requiredForAdvertise(context: Context): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE)
    } else {
        emptyArray()
    }

    fun missingForScan(context: Context): List<String> = requiredForScan(context).filter { missing(context, it) }

    fun missingForConnect(context: Context): List<String> = requiredForConnect(context).filter { missing(context, it) }

    fun missingForNotifications(context: Context): List<String> =
        requiredForNotifications(context).filter { missing(context, it) }

    fun canConnect(context: Context): Boolean = missingForConnect(context).isEmpty()

    fun canAdvertise(context: Context): Boolean =
        requiredForAdvertise(context).none { missing(context, it) }

    fun canScan(context: Context): Boolean = missingForScan(context).isEmpty()

    fun missing(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED

    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter

    fun humanMessage(missing: List<String>): String = when {
        missing.any { it == Manifest.permission.BLUETOOTH_SCAN } -> "需要「附近的设备」权限才能搜索手机"
        missing.any { it == Manifest.permission.BLUETOOTH_CONNECT } -> "需要蓝牙连接权限"
        missing.any { it == Manifest.permission.BLUETOOTH_ADVERTISE } -> "需要蓝牙广播权限，才能被手表搜索到"
        missing.any { it == Manifest.permission.ACCESS_FINE_LOCATION } -> "Android 11 及以下搜索设备需要位置权限"
        missing.any { it == Manifest.permission.POST_NOTIFICATIONS } -> "需要通知权限用于后台传输"
        else -> "蓝牙权限不足"
    }
}
