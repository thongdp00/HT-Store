package com.ht.store;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

public class InstallReceiver extends BroadcastReceiver {
    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            return;
        }
        String text;
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS:
                text = "Cài đặt thành công";
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                text = "Đã hủy cài đặt";
                break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                text = "Xung đột chữ ký: hãy gỡ bản cũ rồi cài lại";
                break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                text = "Ứng dụng không tương thích với thiết bị";
                break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                text = "Không đủ bộ nhớ";
                break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                text = "File APK bị lỗi hoặc thiếu thành phần";
                break;
            default:
                text = "Cài đặt thất bại: "
                        + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show();
    }
}
