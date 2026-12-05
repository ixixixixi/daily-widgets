package com.dot.dailywidgets;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class Store {
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("local", Context.MODE_PRIVATE); }
    // 주차 기록 동시성 (v1.1.11): 저장·초기화·후속(주소/지도) 작업을 이 잠금으로
    // 직렬화하고, parking_gen(기록 세대)으로 늦게 도착한 이전 작업의 결과를 버린다.
    // parking_reset_at은 초기화 시각 — 그 이전에 시작된 사진 흐름의 저장을 막는다.
    static final Object PARK_LOCK=new Object();
    static long parkingGen(Context c) { return prefs(c).getLong("parking_gen", 0); }
    static String label(Context c) { return prefs(c).getString("med_name", "오늘의 약"); }
    static long dose(Context c) { return prefs(c).getLong("dose", 0); }
    static boolean isToday(long when) {
        return when > 0 && Instant.ofEpochMilli(when).atZone(ZoneId.systemDefault()).toLocalDate().equals(LocalDate.now());
    }
    static String todayLabel() {
        return DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREA).format(LocalDate.now());
    }
    static String timeOnly(long when) {
        return DateTimeFormatter.ofPattern("HH:mm", Locale.KOREA).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(when));
    }
    static String clock(long when) {
        return DateTimeFormatter.ofPattern("M/d HH:mm", Locale.KOREA).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(when));
    }
    // 주차 사진 EXIF에서 캐치한 위치 표시 문자열: 주소가 있으면 주소 우선,
    // 없으면 좌표(소수 5자리). 위치 기록이 없으면 빈 문자열.
    static String parkingLocation(Context c) {
        try {
            String addr=prefs(c).getString("parking_addr","");
            if (addr!=null && !addr.trim().isEmpty()) return addr.trim();
            String lat=prefs(c).getString("parking_lat","");
            String lng=prefs(c).getString("parking_lng","");
            if (lat!=null && lng!=null && !lat.isEmpty() && !lng.isEmpty()) {
                double la=Double.parseDouble(lat), ln=Double.parseDouble(lng);
                // 좌표 유효성 검증 (v1.1.11): 유한하고 범위 안일 때만 표시한다.
                if (Double.isFinite(la) && Double.isFinite(ln)
                    && Math.abs(la)<=90.0 && Math.abs(ln)<=180.0) {
                    return String.format(Locale.KOREA,"%.5f, %.5f",la,ln);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }
    // 위젯 안에 표시할 정적 지도 이미지 캐시 파일 (저장 시점에 만들어 둔다, v1.1.9).
    static File parkingMapFile(Context c) { return new File(c.getFilesDir(),"park-map.png"); }
    // 지도 캐시 임시 파일 (v1.1.11): 여기에 먼저 쓰고, 기록 세대가 그대로일 때만
    // rename으로 교체해 위젯이 반만 쓰인 파일을 읽지 않게 한다.
    static File parkingMapTempFile(Context c) { return new File(c.getFilesDir(),"park-map.tmp"); }
    static void mark(Context c) {
        if (!isToday(dose(c))) {
            prefs(c).edit().putLong("previous_dose",dose(c)).putLong("dose",System.currentTimeMillis()).apply();
            AppLog.log(c, "MED MARK 복용 체크 date=" + todayLabel());
        } else {
            AppLog.log(c, "MED MARK 건너뜀 (오늘 이미 기록됨)");
        }
        Widgets.refreshMed(c);
    }
    static void undo(Context c) {
        if (isToday(dose(c))) {
            prefs(c).edit().putLong("dose",prefs(c).getLong("previous_dose",0)).remove("previous_dose").apply();
            AppLog.log(c, "MED UNDO 복용 기록 되돌리기");
        }
        Widgets.refreshMed(c);
    }
}
