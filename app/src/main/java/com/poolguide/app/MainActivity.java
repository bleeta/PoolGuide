package com.poolguide.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQUEST_CAPTURE = 100;
    private MediaProjectionManager projectionManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        projectionManager = getSystemService(MediaProjectionManager.class);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setPadding(50, 60, 50, 60);
        layout.setBackgroundColor(Color.rgb(20, 25, 34));

        TextView title = new TextView(this);
        title.setText("PoolGuide");
        title.setTextColor(Color.WHITE);
        title.setTextSize(32);
        title.setGravity(Gravity.CENTER);

        TextView info = new TextView(this);
        info.setText(
                "Nakładka do 8 Ball Pool\n\n" +
                "Pokazuje orientacyjne tory białej i kolorowych bil, " +
                "odbicia od band oraz możliwe wpadki do łuz.\n\n" +
                "1. Włącz wyświetlanie nad innymi aplikacjami.\n" +
                "2. Udostępnij ekran.\n" +
                "3. Otwórz grę w poziomie i zacznij celować.\n\n" +
                "Pierwsza kalibracja jest przygotowana pod Galaxy A54 " +
                "i stół ze zrzutu 2340 × 1080."
        );
        info.setTextColor(Color.rgb(215, 225, 235));
        info.setTextSize(17);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, 35, 0, 45);

        Button start = new Button(this);
        start.setText("URUCHOM NAKŁADKĘ");
        start.setOnClickListener(v -> beginStart());

        Button stop = new Button(this);
        stop.setText("ZAMKNIJ NAKŁADKĘ");
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, GuideService.class));
            Toast.makeText(this, "Nakładka zatrzymana", Toast.LENGTH_SHORT).show();
        });

        layout.addView(title);
        layout.addView(info);
        layout.addView(start);
        layout.addView(stop);
        setContentView(layout);
    }

    private void beginStart() {
        if (!Settings.canDrawOverlays(this)) {
            Intent permission = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())
            );
            startActivity(permission);
            Toast.makeText(
                    this,
                    "Zezwól na nakładkę, wróć do PoolGuide i ponownie naciśnij START",
                    Toast.LENGTH_LONG
            ).show();
            return;
        }

        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    200
            );
        }

        startActivityForResult(
                projectionManager.createScreenCaptureIntent(),
                REQUEST_CAPTURE
        );
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                Intent service = new Intent(this, GuideService.class);
                service.setAction(GuideService.ACTION_START);
                service.putExtra(GuideService.EXTRA_RESULT_CODE, resultCode);
                service.putExtra(GuideService.EXTRA_RESULT_DATA, data);
                startForegroundService(service);
                Toast.makeText(
                        this,
                        "Możesz teraz otworzyć 8 Ball Pool",
                        Toast.LENGTH_LONG
                ).show();
            } else {
                Toast.makeText(
                        this,
                        "Nie udzielono zgody na przechwytywanie ekranu",
                        Toast.LENGTH_SHORT
                ).show();
            }
        }
    }
}
