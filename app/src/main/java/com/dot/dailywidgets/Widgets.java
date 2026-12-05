package com.dot.dailywidgets;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;
import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

public abstract class Widgets extends AppWidgetProvider {
    static final String MARK = "com.dot.dailywidgets.MARK";
    static final String RESET_PARK = "com.dot.dailywidgets.RESET_PARK";
    static final String MIDNIGHT = "com.dot.dailywidgets.MIDNIGHT";
    abstract String kind();
    abstract int layout();

    public static final class Med extends Widgets {
        @Override String kind() { return "med"; }
        @Override int layout() { return R.layout.widget_med; }
    }
    public static final class Park extends Widgets {
        @Override String kind() { return "park"; }
        @Override int layout() { return R.layout.widget_park; }
    }

    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        // 위젯 하나가 실패해도 다른 위젯/앱까지 죽지 않게 개별로 감싼다.
        for (int id : ids) {
            try { update(c, manager, id); }
            catch (Throwable e) { AppLog.log(c, "WIDGET UPDATE FAIL kind=" + kind() + " id=" + id, e); }
        }
    }
    @Override public void onEnabled(Context c) {
        super.onEnabled(c);
        if ("med".equals(kind())) scheduleMidnight(c);
    }
    @Override public void onReceive(Context c, Intent intent) {
        try {
            super.onReceive(c,intent);
            String action=intent.getAction();
            if (MARK.equals(action) && "med".equals(kind())) {
                AppLog.log(c, "WIDGET med MARK 수신");
                Store.mark(c);
            }
            if (RESET_PARK.equals(action) && "park".equals(kind())) {
                // 위젯 초기화 버튼: 확인 없이 사진 파일+기록 전체를 비우고 빈 상태로 갱신한다.
                AppLog.log(c, "WIDGET park RESET 수신 — 주차 기록 초기화");
                clearParking(c);
                refreshPark(c);
            }
            if (MIDNIGHT.equals(action) && "med".equals(kind())) {
                // 자정 알람 (v1.1.11): 날짜가 바뀐 상태로 복약 위젯을 다시 그리고
                // 다음 자정을 다시 예약한다.
                AppLog.log(c, "WIDGET med MIDNIGHT 수신 — 자정 리셋");
                refreshMed(c);
                scheduleMidnight(c);
            }
            if (Intent.ACTION_BOOT_COMPLETED.equals(action) && "med".equals(kind())) {
                scheduleMidnight(c);
            }
            if (Intent.ACTION_TIMEZONE_CHANGED.equals(action) || Intent.ACTION_TIME_CHANGED.equals(action)) {
                // 시간/시간대 변경: 자기 종류만 갱신한다. 양쪽 리시버가 둘 다
                // 전체를 갱신하면 위젯마다 두 번씩 갱신되는 이중 갱신이 된다.
                if ("med".equals(kind())) { refreshMed(c); scheduleMidnight(c); }
                else refreshPark(c);
            }
        } catch (Throwable e) {
            AppLog.log(c, "WIDGET onReceive FAIL kind=" + kind(), e);
        }
    }

    // 다음 현지 자정(+30초 여유)에 Med 위젯 갱신을 예약한다 (v1.1.11).
    // 매니페스트 DATE_CHANGED는 최신 안드로이드에서 정적 리시버로 전달되지 않아
    // 자정 리셋이 누락됐던 것(3자 검수 공통 지적)을 알람으로 교체한 것이다.
    // 정확한 알람 권한이 있으면 정확히, 없으면 허용 범위에서 가장 이른
    // 비정확 알람으로 건다. 같은 PendingIntent라 재예약은 교체로 동작한다.
    static void scheduleMidnight(Context c) {
        try {
            AlarmManager am=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);
            if (am==null) return;
            PendingIntent pi=PendingIntent.getBroadcast(c,41,
                new Intent(c,Med.class).setAction(MIDNIGHT),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Calendar cal=Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY,0);
            cal.set(Calendar.MINUTE,0);
            cal.set(Calendar.SECOND,30);
            cal.set(Calendar.MILLISECOND,0);
            if (cal.getTimeInMillis()<=System.currentTimeMillis()) cal.add(Calendar.DATE,1);
            long trigger=cal.getTimeInMillis();
            if (Build.VERSION.SDK_INT>=31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,trigger,pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,trigger,pi);
            }
            AppLog.log(c,"MED MIDNIGHT 알람 예약 trigger="+trigger);
        } catch (Throwable e) {
            AppLog.log(c,"MED MIDNIGHT 알람 예약 실패",e);
        }
    }

    static void refresh(Context c) { refreshKind(c,true,true); }
    static void refreshMed(Context c) { refreshKind(c,true,false); }
    static void refreshPark(Context c) { refreshKind(c,false,true); }
    // 종류별 갱신 (v1.1.11): 복약 체크가 주차 위젯(비트맵 디코드 포함)까지
    // 갱신하지 않게 나눈다.
    private static void refreshKind(Context c,boolean med,boolean park) {
        try {
            AppWidgetManager manager=AppWidgetManager.getInstance(c);
            List<Widgets> targets=new ArrayList<>();
            if (med) targets.add(new Med());
            if (park) targets.add(new Park());
            for (Widgets w:targets) {
                try { w.onUpdate(c,manager,manager.getAppWidgetIds(new ComponentName(c,w.getClass()))); }
                catch (Throwable e) { AppLog.log(c, "WIDGET REFRESH FAIL kind=" + w.kind(), e); }
            }
        } catch (Throwable e) {
            AppLog.log(c, "WIDGET REFRESH FAIL", e);
        }
    }

    private static PendingIntent screen(Context c,String screen,int code) {
        Intent i=new Intent(c,MainActivity.class).setAction("com.dot.dailywidgets.OPEN."+screen)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c,code,i,PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void update(Context c,AppWidgetManager manager,int id) {
        try {
            manager.updateAppWidget(id, buildViews(c));
        } catch (Throwable e) {
            AppLog.log(c, "WIDGET build FAIL kind=" + kind() + " id=" + id, e);
            // 폴백: 비트맵을 아예 빼고 텍스트+클릭만으로 다시 시도한다 (v1.1.11).
            // 비트맵 용량 초과가 원인이면 같은 비트맵을 다시 넣는 폴백도 똑같이
            // 실패하므로, 폴백은 비트맵 없는 뷰로 분리한다.
            try { manager.updateAppWidget(id, buildViews(c,false)); }
            catch (Throwable e2) { AppLog.log(c, "WIDGET fallback FAIL kind=" + kind() + " id=" + id, e2); }
        }
    }

    // withBitmaps=false면 주차 사진·지도 비트맵을 넣지 않는 텍스트 전용 뷰 (폴백용).
    private RemoteViews buildViews(Context c,boolean withBitmaps) {
        RemoteViews v=new RemoteViews(c.getPackageName(),layout());
        if ("med".equals(kind())) {
            long at=Store.dose(c);
            boolean done=Store.isToday(at);
            v.setImageViewResource(R.id.widget_icon,
                done ? R.drawable.ic_pill_check : R.drawable.ic_pill);
            v.setTextViewText(R.id.widget_date,Store.todayLabel());
            v.setTextViewText(R.id.widget_body,
                Store.label(c)+(done ? " · 완료 "+Store.timeOnly(at) : " · 오늘 기록 없음"));
            v.setTextViewText(R.id.widget_action,done ? "OFF" : "ON");
            v.setOnClickPendingIntent(R.id.widget_root,screen(c,"med",10));
            // 끝의 ▼ 버튼 (v1.1.17): 복용 상세(약 정보·오늘 메모)를 넣고 보는
            // 앱 복용 화면으로 간다.
            v.setOnClickPendingIntent(R.id.widget_detail,screen(c,"med",12));
            if (!done) v.setOnClickPendingIntent(R.id.widget_action,
                PendingIntent.getBroadcast(c,11,new Intent(c,Med.class).setAction(MARK),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } else {
            String label=Store.prefs(c).getString("parking",null);
            long at=Store.prefs(c).getLong("parking_at",0);
            boolean hasPhoto=parkingPhotoFile(c)!=null;
            boolean hasRecord=hasPhoto || at>0 || (label!=null && !label.isEmpty());
            v.setTextViewText(R.id.widget_body,
                label!=null && !label.isEmpty() ? label : "저장된 위치 없음");
            // 위치 기록은 OCR 문구 아래 별도 줄(widget_loc)에 항상 표시한다 (v1.1.8):
            // 주소(없으면 좌표)가 있으면 그 값, 없으면 '위치 기록 없음'.
            String loc=Store.parkingLocation(c);
            v.setTextViewText(R.id.widget_loc,loc.isEmpty() ? "위치 기록 없음" : loc);
            // 메타 줄은 저장 시각만 — 위치와 합치지 않는다. 사진 촬영 안내는
            // 아래 '사진 찍기 ›' 액션이 담당한다.
            v.setTextViewText(R.id.widget_meta,at>0 ? Store.clock(at)+" 저장" : "");
            v.setTextViewText(R.id.widget_action,"사진 찍기 ›");
            // 사용자 메모 (v1.1.16, 입력 경로 v1.1.18): 기록이 있으면 메모 칸을
            // 지도 아래(오른쪽 칸)에 항상 보인다 — 비어 있으면 '메모 쓰기 ›'
            // 안내를 표시한다. 탭하면 앱을 거치지 않고 메모 입력 창(MemoActivity)이
            // 바로 떠서 그 자리에서 쓰고 저장할 수 있다.
            String memo=Store.prefs(c).getString("parking_memo","");
            boolean hasMemo=memo!=null && !memo.trim().isEmpty();
            v.setTextViewText(R.id.widget_memo,hasMemo ? memo.trim() : "메모 쓰기 ›");
            v.setTextColor(R.id.widget_memo,hasMemo ? 0xff153D73 : 0xff3D5A7A);
            v.setViewVisibility(R.id.widget_memo,hasRecord ? View.VISIBLE : View.GONE);
            Intent memoIntent=new Intent(c,MemoActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            v.setOnClickPendingIntent(R.id.widget_memo,
                PendingIntent.getActivity(c,24,memoIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            // 자동 감지 초안 (v1.1.20): 확정 기록보다 최신인 초안만 한 줄로
            // 보인다. 확정 기록이 들어오면 초안 줄은 사라진다.
            String draft=AutoPark.draftLine(c);
            long draftAt=Store.prefs(c).getLong("auto_draft_at",0);
            boolean showDraft=!draft.isEmpty() && (!hasRecord || draftAt>at);
            v.setTextViewText(R.id.widget_auto,draft);
            v.setViewVisibility(R.id.widget_auto,showDraft ? View.VISIBLE : View.GONE);
            if (showDraft) v.setOnClickPendingIntent(R.id.widget_auto,screen(c,"park",25));
            // 썸네일: 저장된 사진이 있으면 축소 디코드해 넣고, 없거나 실패하면 자동차 아이콘.
            // 폴백(withBitmaps=false)에서는 비트맵을 아예 넣지 않는다.
            Bitmap thumb=withBitmaps && hasPhoto ? loadScaledBitmap(c,parkingPhotoFile(c)) : null;
            if (thumb!=null) v.setImageViewBitmap(R.id.widget_photo,thumb);
            else v.setImageViewResource(R.id.widget_photo,R.drawable.ic_car);
            // 탭 영역 분리 (서로 겹치지 않게 뷰마다 별도 인텐트, v1.1.8 최종):
            //  ① 사진 영역·'사진 찍기'·루트 = 카메라 직행(촬영→자동 저장)
            //  ② 제목·본문(OCR 문구)·위치 줄·메타 = 위치 기록/지도 (MainActivity park_map 경로)
            //  ③ 초기화 버튼 = 브로드캐스트로 기록만 초기화 (카메라가 같이 뜨면 안 됨)
            // 빈 상태(기록 없음)에서는 ②도 카메라로 보낸다 — 'GPS 없음' 안내만
            // 뜨면 어색하다는 검수 지적 (v1.1.11).
            PendingIntent cam=screen(c,"park_camera",20);
            PendingIntent map=screen(c,"park_map",21);
            PendingIntent textTap=hasRecord ? map : cam;
            v.setOnClickPendingIntent(R.id.widget_root,cam);
            v.setOnClickPendingIntent(R.id.widget_action,cam);
            v.setOnClickPendingIntent(R.id.widget_photo,cam);
            v.setOnClickPendingIntent(R.id.widget_title,textTap);
            v.setOnClickPendingIntent(R.id.widget_body,textTap);
            v.setOnClickPendingIntent(R.id.widget_loc,textTap);
            v.setOnClickPendingIntent(R.id.widget_meta,textTap);
            v.setOnClickPendingIntent(R.id.widget_reset,
                PendingIntent.getBroadcast(c,22,new Intent(c,Park.class).setAction(RESET_PARK),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            // 지도 이미지 (v1.1.9): 저장 시점에 캐시된 파일만 읽는다 — 위젯 업데이트
            // 중에는 네트워크를 쓰지 않는다. 캐시가 없으면 영역을 숨긴다(GONE).
            // 탭하면 위치 줄과 같은 park_map 동작.
            Bitmap mapImg=withBitmaps ? loadScaledBitmap(c,Store.parkingMapFile(c)) : null;
            if (mapImg!=null) {
                v.setImageViewBitmap(R.id.widget_map,mapImg);
                v.setViewVisibility(R.id.widget_map,View.VISIBLE);
                v.setOnClickPendingIntent(R.id.widget_map,map);
            } else {
                v.setViewVisibility(R.id.widget_map,View.GONE);
            }
            // 초기화 버튼은 지울 기록이 있을 때만 보인다 (빈 상태에서는 숨겨 오터치 방지).
            v.setViewVisibility(R.id.widget_reset,hasRecord ? View.VISIBLE : View.GONE);
        }
        return v;
    }

    // 주차 기록 전체 초기화: 사진 파일 삭제 + 관련 prefs 전부 제거.
    // 저장 작업과 직렬화한다 (v1.1.11): 기록 세대를 올리고 초기화 시각을 남겨,
    // 초기화 이전에 시작된 저장·후속 작업의 결과가 되살아나지 않게 한다.
    static void clearParking(Context c) {
        try {
            File f;
            boolean removed;
            synchronized(Store.PARK_LOCK) {
                f=parkingPhotoFile(c);
                removed=Store.prefs(c).edit()
                    .remove("parking").remove("parking_photo").remove("parking_at")
                    .remove("parking_lat").remove("parking_lng").remove("parking_addr")
                    .remove("parking_memo")
                    .remove("auto_draft_at").remove("auto_draft_lat")
                    .remove("auto_draft_lng").remove("auto_draft_pressure")
                    .remove("auto_draft_floor").putBoolean("auto_draft_has_floor",false)
                    .putLong("parking_gen",Store.parkingGen(c)+1)
                    .putLong("parking_reset_at",System.currentTimeMillis())
                    .commit();
            }
            if (f!=null) f.delete();
            Store.parkingMapFile(c).delete(); // 정적 지도 캐시도 함께 삭제
            Store.parkingMapTempFile(c).delete();
            AppLog.log(c, "PARK RESET 완료 prefsRemoved=" + removed);
        } catch (Throwable e) {
            AppLog.log(c, "PARK RESET 실패", e);
        }
    }

    // 저장된 주차 사진 파일. 이름 패턴이 맞고 실제 파일이 있을 때만 반환한다.
    private static File parkingPhotoFile(Context c) {
        try {
            String name=Store.prefs(c).getString("parking_photo","");
            if (name==null || !name.matches("park-[0-9]+\\.jpg")) return null;
            File f=new File(c.getFilesDir(),name);
            return f.isFile() ? f : null;
        } catch (Throwable e) { return null; }
    }

    // RemoteViews Binder 용량 제한(1MB)에 걸리지 않게 축소 디코드한다.
    // v1.1.11에서 예산을 강화했고, v1.1.12에서 사진 칸 확대(160dp)에 맞춰
    // 긴 변 448px 이하·전체 12만 화소 이하 + RGB_565(화소당 2바이트)로 조정:
    // 사진+지도를 함께 넣어도 합산 약 480KB로 1MB 아래다.
    // 종전(각 18만 화소·ARGB_8888)으로는 합산 약 1.4MB까지 갈 수 있었다.
    // 실패하면 null (호출부가 폴백 처리).
    private static Bitmap loadScaledBitmap(Context c,File f) {
        try {
            if (f==null || !f.isFile()) return null;
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(f.getPath(),bounds);
            if (bounds.outWidth<=0 || bounds.outHeight<=0) return null;
            int sample=1;
            while (bounds.outWidth/sample>1024 || bounds.outHeight/sample>1024) sample*=2;
            BitmapFactory.Options opt=new BitmapFactory.Options();
            opt.inSampleSize=sample;
            opt.inPreferredConfig=Bitmap.Config.RGB_565;
            Bitmap bmp=BitmapFactory.decodeFile(f.getPath(),opt);
            if (bmp==null) return null;
            double scale=Math.min(1.0,448.0/Math.max(bmp.getWidth(),bmp.getHeight()));
            scale=Math.min(scale,Math.sqrt(120000.0/((double)bmp.getWidth()*bmp.getHeight())));
            if (scale<1.0) {
                Bitmap scaled=Bitmap.createScaledBitmap(bmp,
                    Math.max(1,(int)Math.round(bmp.getWidth()*scale)),
                    Math.max(1,(int)Math.round(bmp.getHeight()*scale)),true);
                if (scaled!=bmp) bmp.recycle();
                bmp=scaled;
            }
            return bmp;
        } catch (Throwable e) {
            AppLog.log(c, "WIDGET park 이미지 디코드 실패 file=" + (f!=null ? f.getName() : "null"), e);
            return null;
        }
    }

    private RemoteViews buildViews(Context c) {
        RemoteViews v=buildViews(c,true);
        if ("med".equals(kind())) {
            long at=Store.dose(c);
            boolean done=Store.isToday(at);
            AppLog.log(c, "WIDGET UPDATE kind=med date=" + Store.todayLabel() + " done=" + done);
            // 음영·비활성 같은 장식성 RemoteViews 반사 호출은 실패해도
            // 기본 표시가 유지되도록 별도로 감싼다.
            try {
                v.setInt(R.id.widget_root,"setBackgroundResource",
                    done ? R.drawable.bg_med_done : R.drawable.bg_med);
                v.setInt(R.id.widget_action,"setBackgroundResource",
                    done ? R.drawable.bg_btn_off : R.drawable.bg_btn_on);
                int main=done ? Color.rgb(0x5f,0x6b,0x66) : Color.rgb(0x16,0x4b,0x37);
                v.setTextColor(R.id.widget_date,main);
                v.setTextColor(R.id.widget_body,
                    done ? Color.rgb(0x5f,0x6b,0x66) : Color.rgb(0x3d,0x5a,0x4f));
                v.setTextColor(R.id.widget_action,
                    done ? Color.rgb(0x6e,0x76,0x72) : Color.WHITE);
                v.setBoolean(R.id.widget_action,"setEnabled",!done);
            } catch (Throwable e) {
                AppLog.log(c, "WIDGET med 장식 적용 실패 (기본 표시 유지)", e);
            }
            // 복용 후에는 완료 버튼에 클릭 인텐트를 아예 달지 않는다
            // (null 인텐트를 달지 않음 — 기본 뷰가 미완료일 때만 단다).
        } else {
            AppLog.log(c, "WIDGET UPDATE kind=park label="
                + Store.prefs(c).getString("parking","") + " hasPhoto=" + (parkingPhotoFile(c)!=null)
                + " loc=" + Store.parkingLocation(c));
        }
        return v;
    }
}
