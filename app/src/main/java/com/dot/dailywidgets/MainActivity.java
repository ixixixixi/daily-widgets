package com.dot.dailywidgets;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.exifinterface.media.ExifInterface;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity {
    private static final int PHOTO=20, CAMERA=21, PERM_MEDIA=31, PERM_LOC=32, PERM_AUTO=33;
    private static final int DARK=0xff17372d, MUTED=0xff4c665d, GREEN=0xff246753;
    // 작업 스레드는 App 소유 executor를 쓴다 (v1.1.11 — 액티비티 수명과 분리.
    // 종전에는 onDestroy에서 shutdown해서 OCR·저장 콜백이 늦게 오면 죽었다).
    private LinearLayout content;
    // OCR·저장 진행 다이얼로그 (파괴 시 안전하게 닫기 위해 필드로 들고 있는다).
    private AlertDialog progressDialog;
    private String section="home";
    private int scanId=0;
    private File capture;
    // 주차 사진 진입 경로: true면 위젯 탭(park_camera)으로 들어온 촬영이라
    // 자동 저장 후 액티비티를 종료해 홈 화면으로 복귀한다.
    private boolean parkFromWidget=false;
    private boolean logShowAll=false;
    // 위치 권한 요청 결과를 기다리는 카메라 실행 (null이면 대기 없음).
    // 값은 그 촬영의 fromWidget 여부 — 결과(허용/거부)가 오면 그대로 실행한다.
    private Boolean pendingCameraFromWidget;
    private int dp(float points){return (int)(points*getResources().getDisplayMetrics().density+0.5f);}
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        AppLog.init(this);
        AppLog.log(this,"MainActivity onCreate");
        capture=new File(new File(getCacheDir(),"capture"),"parking.jpg");
        try {
            if(state!=null) {
                // 재생성(회전·다크모드·프로세스 재생성)에도 촬영 흐름 플래그를
                // 복원한다 (v1.1.11 — 카메라/권한 대기 중 재생성되면 촬영이
                // 누락되거나 홈 복귀가 깨지던 문제).
                parkFromWidget=state.getBoolean("parkFromWidget",false);
                int p=state.getInt("pendingCam",-1);
                pendingCameraFromWidget=p<0 ? null : (p==1);
                setSection(state.getString("section","home"));
            }
            else route(getIntent());
        } catch (Throwable e) {
            AppLog.log(this,"MainActivity 초기 화면 표시 실패",e);
            try { setSection("home"); }
            catch (Throwable e2) { AppLog.log(this,"MainActivity 홈 폴백도 실패",e2); throw e2; }
        }
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("section",section);
        out.putBoolean("parkFromWidget",parkFromWidget);
        out.putInt("pendingCam",pendingCameraFromWidget==null ? -1 : (pendingCameraFromWidget ? 1 : 0));
        super.onSaveInstanceState(out);
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i);setIntent(i);route(i); }
    @Override protected void onResume() {
        super.onResume();
        // 종류별로만 갱신한다. med 화면이면 자정을 넘긴 경우에 대비해
        // 화면 자체도 다시 그린다 (v1.1.11).
        if("med".equals(section)) { medication(); Widgets.refreshMed(this); }
        else if("park".equals(section)) Widgets.refreshPark(this);
        else Widgets.refresh(this);
        maybeRetryParkingMap();
    }
    @Override protected void onDestroy() {
        // 진행 다이얼로그가 창에 매달린 채 파괴되지 않게 마지막으로 닫는다.
        AlertDialog p=progressDialog; progressDialog=null;
        if(p!=null) { try { if(p.isShowing()) p.dismiss(); } catch(Throwable ignored) {} }
        super.onDestroy();
    }
    // 진행 다이얼로그를 안전하게 닫는다: 파괴/종료 중이면 건드리지 않고,
    // 닫다가 예외가 나도 삼킨다.
    private void dismissProgress() {
        AlertDialog p=progressDialog; progressDialog=null;
        if(p==null) return;
        if(isDestroyed() || isFinishing()) return;
        try { if(p.isShowing()) p.dismiss(); } catch(Throwable ignored) {}
    }
    private void route(Intent i) {
        // 최근 앱(Recents)에서 재실행된 경우: 예전 위젯 인텐트(카메라/지도)가
        // 다시 실행되지 않게 홈으로 보낸다 (v1.1.11).
        if((i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)!=0) {
            AppLog.log(this,"ROUTE history 재실행 — 홈으로");
            setSection("home");
            return;
        }
        String action=i.getAction();
        String target=action!=null && action.startsWith("com.dot.dailywidgets.OPEN.")
            ? action.substring("com.dot.dailywidgets.OPEN.".length()) : "home";
        if("park_camera".equals(target)) {
            // 주차 위젯 탭: 선택 메뉴를 거치지 않고 카메라를 바로 실행한다.
            // 자동 저장 후 홈으로 복귀하도록 진입 경로를 표시해둔다.
            AppLog.log(this,"ROUTE park_camera (위젯 탭 → 카메라 직행)");
            parkFromWidget=true;
            setSection("park");
            startCamera(true);
            return;
        }
        if("park_map".equals(target)) {
            // 주차 위젯의 위치 기록 영역 탭: 저장된 좌표로 지도 앱을 연다.
            AppLog.log(this,"ROUTE park_map (위젯 위치 영역 탭 → 지도)");
            openParkingMap();
            return;
        }
        setSection(target);
        if("park_add".equals(target)) photoMenu();
    }
    private void setSection(String target) {
        scanId++;
        section=target.replace("_add","");
        AppLog.log(this,"화면 전환: "+section);
        switch(section) {
            case "med": medication();break;
            case "park": parking();break;
            case "log": logs();break;
            default: section="home";home();
        }
    }
    @Override public void onBackPressed() {
        if("home".equals(section)) super.onBackPressed();
        else setSection("home");
    }
    private TextView text(String s,int size,int color,boolean bold) {
        TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);
        if(bold) v.setTypeface(Typeface.DEFAULT,Typeface.BOLD); return v;
    }
    private GradientDrawable shape(int fill, int r) {
        GradientDrawable b=new GradientDrawable();b.setColor(fill);b.setCornerRadius(dp(r));return b;
    }
    private void frame(String eyebrow,String title,String subtitle) {
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);
        content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20),dp(20),dp(20),dp(26));sc.addView(content);
        setContentView(sc);
        if(!"home".equals(section)) button(content,"‹ 생활 위젯",false,()->setSection("home"));
        TextView tag=text(eyebrow,13,GREEN,true);content.addView(tag);tag.setPadding(0,dp(10),0,dp(5));
        content.addView(text(title,29,DARK,true));
        TextView sub=text(subtitle,15,MUTED,false);sub.setPadding(0,dp(8),0,dp(15));content.addView(sub);
    }
    private LinearLayout card(int color) {
        LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);v.setPadding(dp(16),dp(14),dp(16),dp(14));
        v.setBackground(shape(color,18));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.setMargins(0,0,0,dp(12));content.addView(v,p);return v;
    }
    private void button(LinearLayout parent,String label,boolean primary,Runnable action) {
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextSize(15);
        b.setTextColor(primary ? Color.WHITE : DARK);b.setBackground(shape(primary ? GREEN : 0xffE8EFEB,12));
        b.setMinHeight(dp(46));b.setMinimumHeight(dp(46));b.setPadding(dp(12),0,dp(12),0);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(8);
        parent.addView(b,p);b.setOnClickListener(v->action.run());
    }
    private void home() {
        frame("GALAXY HOME","생활 위젯","자주 쓰는 두 가지를 홈 화면에.");
        homeCard("복용 체크","오늘 먹었는지, 몇 시에 먹었는지","med",0xffDBF4E8,Widgets.Med.class,0);
        homeCard("주차 위치","사진 한 장으로 층·구역·기둥 번호 기억","park",0xffE1EEFF,Widgets.Park.class,R.drawable.ic_car);
        content.addView(text("복용 기록·주차 사진은 이 기기에 저장됩니다.",13,MUTED,false));
        button(content,"로그 보기",false,()->setSection("log"));
    }
    private void homeCard(String label,String desc,String key,int color,Class<?> provider,int iconRes) {
        LinearLayout c=card(color);
        if(iconRes!=0) {
            ImageView icon=new ImageView(this);icon.setImageResource(iconRes);
            icon.setContentDescription(label);icon.setAdjustViewBounds(true);
            icon.setMaxHeight(dp(72));
            LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(dp(72),dp(72));
            ip.bottomMargin=dp(6);c.addView(icon,ip);
        }
        c.addView(text(label,19,DARK,true));c.addView(text(desc,14,MUTED,false));
        button(c,"열기",false,()->setSection(key));
        button(c,"홈 화면에 추가",false,()->pin(provider));
    }
    private void pin(Class<?> provider) {
        AppWidgetManager m=AppWidgetManager.getInstance(this);
        if(!m.isRequestPinAppWidgetSupported() || !m.requestPinAppWidget(new ComponentName(this,provider),null,null))
            message("홈 화면 빈 곳 길게 누르기 → 위젯 → 생활 위젯");
    }
    private void medication() {
        frame("01  복용 체크","오늘 먹었나요?","하루 한 번 탭으로 복용 여부와 시각만 기록합니다.");
        LinearLayout c=card(0xffDBF4E8);
        c.addView(text(Store.label(this),20,DARK,true));
        long at=Store.dose(this);
        if(Store.isToday(at)) {
            c.addView(text("복용 완료 · "+Store.clock(at),17,GREEN,true));
            button(c,"기록 되돌리기",false,()->{ Store.undo(this);medication(); });
        } else {
            c.addView(text("오늘 기록 없음",16,MUTED,false));
            if(at>0) c.addView(text("최근 기록: "+Store.clock(at),14,MUTED,false));
            button(c,"복용 완료",true,()->{ Store.mark(this);medication(); });
        }
        button(content,"표시할 약 이름 변경",false,()->{
            EditText input=edit(Store.label(this),"표시 이름",false);
            new AlertDialog.Builder(this).setTitle("표시 이름").setView(input)
              .setNegativeButton("취소",null).setPositiveButton("저장",(a,b)->{
                String name=input.getText().toString().trim();
                if(!name.isEmpty()) Store.prefs(this).edit().putString("med_name",cap(name,40)).apply();
                Widgets.refreshMed(this);medication();
              }).show();
        });
        // 복용 상세 (v1.1.17): 위젯 끝 ▼ 버튼으로 들어오는 화면의 핵심 영역.
        // 약 정보와 오늘 메모(그날 것만)를 넣고 볼 수 있다.
        // 약 정보는 v1.1.19부터 약마다 따로 등록하는 목록이다 (기존 단일
        // 문자열 med_info가 있으면 첫 항목으로 이어받는다).
        LinearLayout d=card(0xffEFF6F1);
        d.addView(text("복용 상세",17,DARK,true));
        d.addView(text("약 정보",14,GREEN,true));
        org.json.JSONArray meds=medList();
        if(meds.length()==0) d.addView(text("아직 등록한 약이 없어요.",14,MUTED,false));
        for(int i=0;i<meds.length();i++) {
            org.json.JSONObject o=meds.optJSONObject(i);
            if(o==null) continue;
            final String nm=o.optString("name",""), dt=o.optString("detail","");
            final int idx=i;
            d.addView(text(nm,16,DARK,true));
            if(!dt.isEmpty()) d.addView(text(dt,14,MUTED,false));
            button(d,"수정·삭제",false,()->medEditDialog(idx,nm,dt));
        }
        button(d,"약 추가",false,()->medEditDialog(-1,"",""));
        final long todayEpoch=java.time.LocalDate.now().toEpochDay();
        String memoToday=Store.prefs(this).getLong("med_memo_day",-1)==todayEpoch
            ? Store.prefs(this).getString("med_memo","") : "";
        d.addView(text("오늘 메모",14,GREEN,true));
        d.addView(text(memoToday!=null && !memoToday.trim().isEmpty() ? memoToday.trim()
            : "오늘 메모가 없어요.",14,MUTED,false));
        button(d,"오늘 메모 쓰기·수정",false,()->{
            EditText input=edit(memoToday!=null ? memoToday : "","예: 아침 식후 복용, 속쓰림 없음",true);
            new AlertDialog.Builder(this).setTitle("오늘 메모").setView(input)
              .setNegativeButton("취소",null).setPositiveButton("저장",(a,b)->{
                String value=input.getText().toString().trim();
                if(value.isEmpty()) Store.prefs(this).edit()
                    .remove("med_memo").remove("med_memo_day").apply();
                else Store.prefs(this).edit().putString("med_memo",cap(value,300))
                    .putLong("med_memo_day",todayEpoch).apply();
                AppLog.log(this,"MED MEMO EDIT len="+value.length());
                medication();
              }).show();
        });
    }
    // 약 목록 (v1.1.19): prefs "med_list"에 JSON 배열 [{name, detail}]로 보관.
    // 기존 단일 문자열 med_info가 있으면 첫 항목으로 이어받는다.
    private org.json.JSONArray medList() {
        org.json.JSONArray arr=new org.json.JSONArray();
        try {
            String raw=Store.prefs(this).getString("med_list","");
            if(raw!=null && !raw.isEmpty()) {
                arr=new org.json.JSONArray(raw);
            } else {
                String legacy=Store.prefs(this).getString("med_info","");
                if(legacy!=null && !legacy.trim().isEmpty()) {
                    org.json.JSONObject o=new org.json.JSONObject();
                    o.put("name",legacy.trim());
                    o.put("detail","");
                    arr.put(o);
                }
            }
        } catch(Throwable ignored) {}
        return arr;
    }
    private void saveMedList(org.json.JSONArray arr) {
        Store.prefs(this).edit().putString("med_list",arr.toString())
            .remove("med_info").apply();
        AppLog.log(this,"MED LIST 저장 count="+arr.length());
    }
    // 약 추가(idx=-1)/수정·삭제 다이얼로그: 이름 + 상세 두 칸.
    private void medEditDialog(final int idx, String name, String detail) {
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(8),dp(16),0);
        EditText nameIn=edit(name,"약 이름 (예: 파란알)",false);
        EditText detIn=edit(detail,"상세 (예: 1정 · 식후 복용)",true);
        box.addView(nameIn);
        box.addView(detIn);
        AlertDialog.Builder b=new AlertDialog.Builder(this)
            .setTitle(idx<0 ? "약 추가" : "약 수정").setView(box)
            .setNegativeButton("취소",null)
            .setPositiveButton("저장",(a,bb)->{
                String nm=nameIn.getText().toString().trim();
                if(nm.isEmpty()) { message("약 이름을 입력하세요."); return; }
                try {
                    org.json.JSONArray arr=medList();
                    org.json.JSONObject o=new org.json.JSONObject();
                    o.put("name",cap(nm,40));
                    o.put("detail",cap(detIn.getText().toString().trim(),200));
                    if(idx<0) {
                        if(arr.length()>=10) { message("약은 10개까지 등록할 수 있어요."); return; }
                        arr.put(o);
                    } else arr.put(idx,o);
                    saveMedList(arr);
                } catch(Throwable e) { AppLog.log(this,"MED LIST 저장 실패",e); }
                medication();
            });
        if(idx>=0) b.setNeutralButton("삭제",(a,bb)->{
            try {
                org.json.JSONArray arr=medList();
                arr.remove(idx);
                saveMedList(arr);
            } catch(Throwable e) { AppLog.log(this,"MED LIST 삭제 실패",e); }
            medication();
        });
        b.show();
    }
    private void logs() {
        frame("LOG","로그","앱 동작·오류 기록입니다. 문제가 생기면 이 로그를 공유해주세요.");
        String all=AppLog.read(this);
        // 최신이 위 (v1.1.14): 위에서 바로 확인·복사할 수 있게 뒤집어 보여준다.
        // 기본은 최근 200줄만(접기), 펼치면 전체. 공유는 종전대로 전체를 보낸다.
        String shown=AppLog.newestFirst(all,logShowAll?0:200);
        if(shown.length()>50_000) shown=shown.substring(0,50_000);
        TextView v=text(shown,14,DARK,false);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextIsSelectable(true);
        // 버튼부터 위에 둔다 (v1.1.15): 로그가 길어도 스크롤 없이 바로 닿게.
        button(content,logShowAll?"최근 로그만 보기":"이전 로그 펼치기",false,()->{ logShowAll=!logShowAll; logs(); });
        button(content,"로그 공유",true,()->{
            try {
                Intent share=new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT,"생활 위젯 로그")
                    .putExtra(Intent.EXTRA_TEXT,AppLog.read(this));
                startActivity(Intent.createChooser(share,"로그 공유"));
            } catch (Throwable e) { AppLog.log(this,"로그 공유 실패",e); message("공유를 열지 못했어요."); }
        });
        button(content,"로그 지우기",false,()->new AlertDialog.Builder(this).setMessage("로그를 지울까요?")
            .setNegativeButton("유지",null).setPositiveButton("지우기",(d,w)->{
                AppLog.clear(this);AppLog.log(this,"로그 지움");logs();
            }).show());
        LinearLayout c=card(0xffEFF3F0);c.addView(v);
    }
    private void parking() {
        frame("02  주차 위치","차 어디 뒀지?","사진을 찍으면 글자를 읽어 확인 없이 바로 저장합니다.");
        File f=savedPhoto();
        if(f!=null && f.isFile()) {
            LinearLayout c=card(0xffE1EEFF);
            c.addView(text(Store.prefs(this).getString("parking","주차 사진"),22,DARK,true));
            long at=Store.prefs(this).getLong("parking_at",0);
            if(at>0) c.addView(text(Store.clock(at)+" 저장",13,MUTED,false));
            String loc=Store.parkingLocation(this);
            if(!loc.isEmpty()) c.addView(text(loc,13,MUTED,false));
            String curMemo=Store.prefs(this).getString("parking_memo","");
            boolean hasMemo=curMemo!=null && !curMemo.trim().isEmpty();
            if(hasMemo) c.addView(text("메모: "+curMemo.trim(),15,DARK,false));
            try { addPhoto(c,decode(Uri.fromFile(f),1000)); } catch(Exception ignored) {}
            button(c,"사진 크게 보기",false,()->{
                ImageView full=new ImageView(this);full.setAdjustViewBounds(true);
                try { full.setImageBitmap(decode(Uri.fromFile(f),2000)); } catch(Exception e) {message("사진을 열지 못했어요.");return;}
                new AlertDialog.Builder(this).setTitle("주차 사진").setView(full).setPositiveButton("닫기",null).show();
            });
            button(c,"위치 텍스트 수정",false,()->{
                // 자동 저장이 잘못 읽은 문구를 넣을 수 있어 직접 고칠 길을 둔다.
                // 다이얼로그를 연 시점의 기록 식별값(저장 시각+사진 파일명)을 잡아두고,
                // 저장할 때 현재 기록과 일치할 때만 쓴다 (v1.1.11 — 그 사이 위젯에서
                // 초기화/새 저장이 일어나면 옛 편집이 새 기록에 붙는 것을 막는다).
                final long recAt=Store.prefs(this).getLong("parking_at",0);
                final String recPhoto=Store.prefs(this).getString("parking_photo","");
                EditText input=edit(Store.prefs(this).getString("parking",""),"예: 지하 2층 · C17",false);
                AlertDialog dlg=new AlertDialog.Builder(this).setTitle("위치 텍스트 수정").setView(input)
                  .setNegativeButton("취소",null).setPositiveButton("저장",null).create();
                dlg.setOnShowListener(d->dlg.getButton(-1).setOnClickListener(v->{
                    String value=input.getText().toString().trim();
                    if(value.isEmpty()) {input.setError("위치 텍스트를 입력하세요.");return;}
                    boolean stale, committed;
                    synchronized(Store.PARK_LOCK) {
                        stale=Store.prefs(this).getLong("parking_at",0)!=recAt
                            || !String.valueOf(recPhoto).equals(
                                String.valueOf(Store.prefs(this).getString("parking_photo","")));
                        committed=!stale && Store.prefs(this).edit().putString("parking",cap(value,100)).commit();
                    }
                    if(stale) {
                        AppLog.log(this,"PARK LABEL EDIT 버려짐 (기록이 바뀜)");
                        dlg.dismiss();parking();message("기록이 바뀌어 고치지 않았어요.");
                    } else if(committed) {
                        AppLog.log(this,"PARK LABEL EDIT label="+cap(value,100));
                        Widgets.refreshPark(this);dlg.dismiss();parking();message("위치 텍스트를 고쳤어요.");
                    } else message("텍스트를 고치지 못했어요.");
                }));
                dlg.show();
            });
            button(c,hasMemo?"메모 수정":"메모 쓰기",false,()->{
                // 메모도 위치 텍스트와 같은 식별값 가드로 저장한다 (v1.1.16).
                // 빈 값으로 저장하면 메모가 지워진다.
                final long recAt=Store.prefs(this).getLong("parking_at",0);
                final String recPhoto=Store.prefs(this).getString("parking_photo","");
                EditText input=edit(Store.prefs(this).getString("parking_memo",""),"예: 짐은 트렁크에 · 3시간 무료주차",true);
                AlertDialog dlg=new AlertDialog.Builder(this).setTitle("메모").setView(input)
                  .setNegativeButton("취소",null).setPositiveButton("저장",null).create();
                dlg.setOnShowListener(d->dlg.getButton(-1).setOnClickListener(v->{
                    String value=input.getText().toString().trim();
                    boolean stale, committed;
                    synchronized(Store.PARK_LOCK) {
                        stale=Store.prefs(this).getLong("parking_at",0)!=recAt
                            || !String.valueOf(recPhoto).equals(
                                String.valueOf(Store.prefs(this).getString("parking_photo","")));
                        if(stale) committed=false;
                        else if(value.isEmpty())
                            committed=Store.prefs(this).edit().remove("parking_memo").commit();
                        else
                            committed=Store.prefs(this).edit().putString("parking_memo",cap(value,200)).commit();
                    }
                    if(stale) {
                        AppLog.log(this,"PARK MEMO EDIT 버려짐 (기록이 바뀜)");
                        dlg.dismiss();parking();message("기록이 바뀌어 메모를 저장하지 않았어요.");
                    } else if(committed) {
                        AppLog.log(this,"PARK MEMO EDIT len="+value.length());
                        Widgets.refreshPark(this);dlg.dismiss();parking();
                        message(value.isEmpty() ? "메모를 지웠어요." : "메모를 저장했어요.");
                    } else message("메모를 저장하지 못했어요.");
                }));
                dlg.show();
            });
            button(c,"주차 기록 초기화",false,()->new AlertDialog.Builder(this).setMessage("사진과 위치 기록을 초기화할까요?")
                .setNegativeButton("유지",null).setPositiveButton("초기화",(d,w)->{
                    // 위젯 초기화와 같은 경로로 비운다 (세대 증가+초기화 시각 기록 포함).
                    Widgets.clearParking(this);
                    Widgets.refreshPark(this);parking();
                }).show());
        } else {
            LinearLayout c=card(0xffE1EEFF);
            ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.ic_car);
            icon.setContentDescription("주차 위치");icon.setAdjustViewBounds(true);
            icon.setMaxHeight(dp(110));
            LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(dp(110),dp(110));
            ip.bottomMargin=dp(6);c.addView(icon,ip);
            c.addView(text("아직 저장한 주차 사진이 없어요.",16,MUTED,false));
        }
        // 자동 감지 (v1.1.20): 차에서 내리면 초안을 만드는 보조 기능.
        // 확정 기록은 사진 기록 그대로이고, 자동 감지는 초안만 제안한다.
        LinearLayout a=card(0xffE1EEFF);
        a.addView(text("자동 감지",17,DARK,true));
        boolean autoOn=AutoPark.enabled(this);
        a.addView(text(autoOn ? "켜짐 — 차에서 내리면 자동 초안을 만들어요."
            : "꺼짐 — 켜면 차에서 내릴 때 시각·위치·기압을 초안으로 남겨요.",13,MUTED,false));
        button(a,autoOn ? "자동 감지 끄기" : "자동 감지 켜기",false,()->{
            if(AutoPark.enabled(this)) {
                Store.prefs(this).edit().putBoolean("auto_park_enabled",false).apply();
                AutoPark.unregister(this);
                parking();
            } else if(android.os.Build.VERSION.SDK_INT>=29
                && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION)
                    !=PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    new String[]{Manifest.permission.ACTIVITY_RECOGNITION},PERM_AUTO);
            } else {
                Store.prefs(this).edit().putBoolean("auto_park_enabled",true).apply();
                AutoPark.register(this);
                parking();
            }
        });
        String draftLine=AutoPark.draftLine(this);
        if(!draftLine.isEmpty()) {
            a.addView(text("초안: "+draftLine,14,DARK,false));
            button(a,"초안 지우기",false,()->{
                AutoPark.clearDraft(this); Widgets.refreshPark(this); parking();
            });
        }
        long refAt=Store.prefs(this).getLong("auto_ref_at",0);
        if(refAt>0) {
            a.addView(text("층 기준: "
                +AutoPark.floorLabel(Store.prefs(this).getInt("auto_ref_floor",1))
                +" · "+Store.prefs(this).getFloat("auto_ref_pressure",0f)+"hPa · "
                +Store.clock(refAt)+" 등록 (12시간 유효)",13,MUTED,false));
        } else {
            a.addView(text("층 기준이 없어요. 자주 가는 주차장의 기준 층에서 등록하면 층을 추정해요.",13,MUTED,false));
        }
        button(a,"지금 층을 기준으로 등록",false,()->{
            EditText input=edit("","지금 있는 층 (예: 1, B1, B2)",false);
            new AlertDialog.Builder(this).setTitle("층 기준 등록").setView(input)
              .setNegativeButton("취소",null)
              .setPositiveButton("등록",(d,w)->{
                  Integer fl=AutoPark.parseFloor(input.getText().toString());
                  if(fl==null) { message("층을 알아볼 수 없어요. 예: 1, B1, B2"); return; }
                  message("기압을 재는 중이에요…");
                  AutoPark.readPressure(this,pv->runOnUiThread(()->{
                      if(pv==null) { message("기압 센서가 없거나 읽지 못했어요."); return; }
                      Store.prefs(this).edit().putFloat("auto_ref_pressure",pv)
                          .putInt("auto_ref_floor",fl)
                          .putLong("auto_ref_at",System.currentTimeMillis()).apply();
                      AppLog.log(this,"AUTO PARK 기준 등록 floor="
                          +AutoPark.floorLabel(fl)+" pressure="+pv);
                      message("기준을 등록했어요: "+AutoPark.floorLabel(fl));
                      parking();
                  }));
              }).show();
        });
        if(refAt>0) button(a,"층 기준 해제",false,()->{
            Store.prefs(this).edit().remove("auto_ref_at").remove("auto_ref_pressure")
                .remove("auto_ref_floor").apply();
            parking();
        });
        button(content,"사진 추가",true,this::photoMenu);
    }
    private File savedPhoto() {
        String f=Store.prefs(this).getString("parking_photo","");
        return f.matches("park-[0-9]+\\.jpg") ? new File(getFilesDir(),f) : null;
    }
    // 저장된 EXIF 좌표로 시스템 지도 앱을 연다 (인앱 지도 SDK/API 키 없음).
    // geo: 인텐트를 받는 앱이 없으면 웹 구글 지도로 폴백하고, 좌표가 없는
    // 기록이면 지도를 열지 않고 주차 화면에서 GPS가 없음을 알린다.
    private void openParkingMap() {
        String latS=Store.prefs(this).getString("parking_lat","");
        String lngS=Store.prefs(this).getString("parking_lng","");
        Double lat=null,lng=null;
        try {
            if(latS!=null && lngS!=null && !latS.isEmpty() && !lngS.isEmpty()) {
                lat=Double.parseDouble(latS);
                lng=Double.parseDouble(lngS);
            }
        } catch(Exception ignored) {}
        if(lat==null || lng==null || !validCoord(lat,lng)) {
            AppLog.log(this,"PARK MAP 좌표 없음 — 주차 화면으로 안내");
            setSection("park");
            message("이 기록에는 GPS가 없어요.");
            return;
        }
        AppLog.log(this,"PARK MAP 열기 lat="+lat+" lng="+lng);
        setSection("park");
        String q=lat+","+lng;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("geo:"+q+"?q="+q+Uri.encode("(주차 위치)"))));
            finish();
            return;
        } catch(Exception e) {
            AppLog.log(this,"PARK MAP geo 인텐트 실패 — 웹 지도로 폴백",e);
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.google.com/maps?q="+q)));
            finish();
        } catch(Exception e) {
            AppLog.log(this,"PARK MAP 웹 지도도 실패",e);
            message("지도를 열 수 없어요.");
        }
    }
    private void photoMenu() {
        // 앱 안에서 들어온 촬영/선택은 저장 후 주차 화면에 머문다.
        parkFromWidget=false;
        showPhotoMenu();
    }
    private void showPhotoMenu() {
        new AlertDialog.Builder(this).setTitle("주차 사진 추가").setItems(new String[]{"사진 찍기","사진 선택"},(d,n)->{
            try {
                if(n==0) startCamera(false);
                else pickPhoto();
            } catch(Exception e) { message("사진 앱을 열 수 없어요. 다른 방법으로 선택해보세요."); }
        }).show();
    }
    // 갤러리 선택 전, 사진 위치정보 권한(ACCESS_MEDIA_LOCATION)을 먼저 요청한다 (v1.1.8).
    // 위치 추적 권한이 아니라 사진 EXIF의 GPS를 읽기 위한 권한 — 안드로이드 10+는
    // 이 권한이 없으면 앱이 선택한 사진의 위치정보를 가려서(redaction) 돌려줘서
    // GPS가 있는 사진도 '없음'으로 읽혔다 (2026-12-05 실기기 판정).
    // 거부돼도 선택 자체는 진행하되, GPS를 못 읽을 수 있음을 로그와 토스트로 알린다.
    private void pickPhoto() {
        if(Build.VERSION.SDK_INT>=29
            && checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)!=PackageManager.PERMISSION_GRANTED) {
            // 한 번 거부한 뒤에는 선택할 때마다 요청·토스트를 반복하지 않는다 (v1.1.11).
            if(Store.prefs(this).getBoolean("perm_media_asked",false)) {
                AppLog.log(this,"PARK 사진 선택 — ACCESS_MEDIA_LOCATION 이미 요청한 적 있어 건너뜀");
                launchPicker();
                return;
            }
            Store.prefs(this).edit().putBoolean("perm_media_asked",true).apply();
            AppLog.log(this,"PARK 사진 선택 — ACCESS_MEDIA_LOCATION 권한 요청");
            try {
                requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},PERM_MEDIA);
                return;
            } catch(Exception e) {
                AppLog.log(this,"PARK 권한 요청 실패 — 권한 없이 선택 진행",e);
            }
        }
        launchPicker();
    }
    @Override public void onRequestPermissionsResult(int code,String[] perms,int[] results) {
        super.onRequestPermissionsResult(code,perms,results);
        if(code==PERM_LOC) {
            // 주차 카메라 실행 전에 요청한 위치 권한 결과. 허용/거부와 무관하게
            // 대기 중인 카메라는 실행한다 — 허용되면 그 촬영분부터 위치가 붙고,
            // 거부되면 위치 없이 저장한다 (안내는 로그와 토스트로).
            boolean granted=false;
            for(int r:results) if(r==PackageManager.PERMISSION_GRANTED) { granted=true; break; }
            AppLog.log(this,"PARK 위치 권한(FINE/COARSE) 결과 granted="+granted);
            if(!granted) message("위치 권한이 없어 위치 없이 저장해요.");
            Boolean pending=pendingCameraFromWidget;
            pendingCameraFromWidget=null;
            if(pending!=null) launchCamera(pending);
            return;
        }
        if(code==PERM_AUTO) {
            // 주차 자동 감지를 켤 때 요청한 활동 인식 권한 결과.
            boolean granted=results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED;
            AppLog.log(this,"AUTO PARK 활동 인식 권한 결과 granted="+granted);
            if(granted) {
                Store.prefs(this).edit().putBoolean("auto_park_enabled",true).apply();
                AutoPark.register(this);
                message("자동 감지를 켰어요.");
            } else {
                message("활동 인식 권한이 없어 자동 감지를 켤 수 없어요.");
            }
            if("park".equals(section)) parking();
            return;
        }
        if(code!=PERM_MEDIA) return;
        boolean granted=results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED;
        AppLog.log(this,"PARK ACCESS_MEDIA_LOCATION 결과 granted="+granted);
        if(!granted) message("사진 위치 권한이 없어 사진 속 GPS를 읽지 못할 수 있어요.");
        launchPicker();
    }
    // 갤러리 피커는 MediaStore 방식(ACTION_PICK)이 1차 — setRequireOriginal이 동작하는
    // MediaStore Uri를 돌려준다. 피커를 못 열면 OPEN_DOCUMENT로 폴백한다.
    private void launchPicker() {
        try {
            Intent pick=new Intent(Intent.ACTION_PICK,MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            startActivityForResult(pick,PHOTO);
            AppLog.log(this,"PARK 갤러리 피커 실행 (MediaStore ACTION_PICK)");
        } catch(Exception e) {
            AppLog.log(this,"PARK MediaStore 피커 실패 — OPEN_DOCUMENT로 폴백",e);
            try {
                Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
                startActivityForResult(pick,PHOTO);
            } catch(Exception e2) {
                AppLog.log(this,"PARK OPEN_DOCUMENT 폴백도 실패",e2);
                message("사진 앱을 열 수 없어요. 다른 방법으로 선택해보세요.");
            }
        }
    }
    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED;
    }
    // 카메라 촬영을 바로 시작한다. 위치 권한이 없으면 먼저 요청하고(v1.1.10),
    // 결과가 오면 허용/거부와 무관하게 카메라를 실행한다 — 허용되면 그 촬영분부터
    // 저장 순간의 위치를 받아 붙이고, 거부되면 위치 없이 저장한다.
    private void startCamera(boolean fromWidget) {
        if(!hasLocationPermission()) {
            // 한 번 거부한 뒤에는 촬영할 때마다 요청·토스트를 반복하지 않는다 (v1.1.11).
            // 권한이 필요해지면 사용자가 시스템 설정에서 직접 켜면 된다.
            if(Store.prefs(this).getBoolean("perm_loc_asked",false)) {
                AppLog.log(this,"PARK 카메라 — 위치 권한 이미 요청한 적 있어 건너뜀 fromWidget="+fromWidget);
                launchCamera(fromWidget);
                return;
            }
            Store.prefs(this).edit().putBoolean("perm_loc_asked",true).apply();
            AppLog.log(this,"PARK 카메라 실행 전 위치 권한 요청 fromWidget="+fromWidget);
            pendingCameraFromWidget=fromWidget;
            try {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION},PERM_LOC);
                return;
            } catch(Exception e) {
                AppLog.log(this,"PARK 위치 권한 요청 실패 — 권한 없이 촬영 진행",e);
                pendingCameraFromWidget=null;
            }
        }
        launchCamera(fromWidget);
    }
    // 실제 카메라 실행. 위젯 경로(fromWidget=true)에서 실패하면
    // 사진 메뉴(찍기/선택)로 폴백하고, 메뉴에서 온 실패는 안내만 한다.
    private void launchCamera(boolean fromWidget) {
        try {
            capture.getParentFile().mkdirs();capture.delete();
            Uri uri=FileProvider.getUriForFile(this,getPackageName()+".photos",capture);
            Intent camera=new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT,uri);
            camera.setClipData(ClipData.newRawUri("parking",uri));
            camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            AppLog.log(this,"PARK 카메라 실행 fromWidget="+fromWidget);
            startActivityForResult(camera,CAMERA);
        } catch(Exception e) {
            AppLog.log(this,"PARK 카메라 실행 실패 fromWidget="+fromWidget,e);
            if(fromWidget) showPhotoMenu();
            else message("사진 앱을 열 수 없어요. 다른 방법으로 선택해보세요.");
        }
    }
    @Override protected void onActivityResult(int r,int result,Intent data) {
        super.onActivityResult(r,result,data);
        if(r!=CAMERA && r!=PHOTO) return;
        if(result!=RESULT_OK) {
            if(r==CAMERA) {
                try { capture.delete(); } catch(Throwable ignored) {}
                if(parkFromWidget) {
                    // 위젯에서 들어온 촬영을 취소하면 앱 주차 화면에 남지 않고
                    // 홈 화면으로 복귀한다 (v1.1.11).
                    parkFromWidget=false;
                    AppLog.log(this,"PARK 위젯 촬영 취소 — 종료");
                    finish();
                }
            }
            return;
        }
        Uri uri=r==CAMERA?Uri.fromFile(capture):data!=null?data.getData():null;
        if(uri==null) return;
        boolean fromWidget=parkFromWidget;
        setSection("park");
        int job=++scanId;
        // 이 사진 흐름의 시작 시각 — 저장 확정 시점에, 이보다 뒤에 초기화가
        // 일어났으면 저장을 버리는 판정에 쓴다 (v1.1.11 저장/초기화 경합 차단).
        long flowStart=System.currentTimeMillis();
        Toast.makeText(this,"사진 여는 중…",Toast.LENGTH_SHORT).show();
        App.worker().execute(()->{
            // EXIF GPS는 원본에서 먼저 읽는다: 카메라 캡처 파일은 디코드 후 지우고,
            // 저장 단계에서 비트맵을 재압축하면 원본 EXIF가 사라지기 때문이다.
            boolean isCamera=r==CAMERA;
            double[] gps=readExifGps(uri,isCamera);
            String gpsSource=gps!=null ? "exif" : null;
            try {
                Bitmap bmp=decode(uri,2048);
                if(gps==null && isCamera) {
                    // 촬영 파일에 EXIF GPS가 없으면 저장 순간의 실시간 위치로 보충한다
                    // (v1.1.10 — 삼성 카메라 인텐트 촬영 파일에는 GPS가 없음이 실기기
                    // 로그로 확정됨). 갤러리 선택분에는 적용하지 않는다: 옛 사진에
                    // 현재 위치를 붙이면 안 된다.
                    gps=fetchLiveLocation();
                    if(gps!=null) gpsSource="live";
                }
                final double[] finalGps=gps;
                final String source=gpsSource;
                runOnUiThread(()->{if(job==scanId&&"park".equals(section)) autoSaveParking(bmp,fromWidget,finalGps,source,flowStart);});
            } catch(Exception e) {
                AppLog.log(this,"PARK 사진 열기 실패",e);
                runOnUiThread(()->{if(job==scanId&&!isDestroyed())message("사진을 읽을 수 없어요. 다른 사진으로 시도해주세요.");});
            } finally {
                // 캡처 임시 파일은 성공/실패와 무관하게 여기서 지운다 (EXIF는
                // 이미 읽은 뒤다).
                if(isCamera) { try { capture.delete(); } catch(Throwable ignored) {} }
            }
        });
    }
    // 사진 자체에 기록된 EXIF GPS를 읽는다 (v1.1.7, 갤러리 경로는 v1.1.8에서 수정).
    // 앱이 실시간 위치를 따는 게 아니라 사진에 이미 있는 기록만 캐치한다.
    // 갤러리 사진은 안드로이드 10+의 위치정보 가림(redaction)을 피하려고
    // ACCESS_MEDIA_LOCATION 권한 하에 setRequireOriginal 원본 스트림으로 읽고,
    // 실패하면 일반 스트림으로 폴백한다 (readGalleryExif).
    // 판정 로그에는 GPS 태그 자체의 존재 여부를 함께 남겨, '태그가 가려진 것'과
    // '원본에 태그가 없는 것'을 구분할 수 있게 한다. HEIC는 exifinterface 1.3.7부터
    // 파싱 가능 (1.0.0은 HEIC 미지원이라 GPS가 있어도 읽지 못했다).
    private double[] readExifGps(Uri uri,boolean isCamera) {
        String source=isCamera?"camera":"photo";
        try {
            ExifInterface ex;
            if(isCamera) {
                ex=new ExifInterface(capture.getPath());
            } else {
                ex=readGalleryExif(uri);
                if(ex==null) return null;
            }
            boolean hasTag=ex.getAttribute(ExifInterface.TAG_GPS_LATITUDE)!=null
                || ex.getAttribute(ExifInterface.TAG_GPS_LONGITUDE)!=null;
            double[] ll=ex.getLatLong();
            AppLog.log(this,"PARK EXIF 판정 source="+source+" gpsTag="+(hasTag?"있음":"없음")
                +" latLong="+(ll!=null ? ll[0]+","+ll[1] : "없음"));
            // 좌표 유효성 검증 (v1.1.11): 깨진 EXIF의 NaN·범위 밖 값은 없는 것으로 친다.
            if(ll!=null && !validCoord(ll[0],ll[1])) {
                AppLog.log(this,"PARK EXIF 좌표 범위 오류 — GPS 없음으로 처리 source="+source);
                return null;
            }
            return ll;
        } catch(Throwable e) {
            AppLog.log(this,"PARK EXIF 읽기 실패 — GPS 없음으로 처리 source="+source,e);
            return null;
        }
    }
    // 갤러리 사진 EXIF 읽기: 원본 요구(setRequireOriginal) 스트림이 1차.
    // MediaStore Uri가 아닌 경우(OPEN_DOCUMENT 폴백 등)나 권한이 없으면
    // setRequireOriginal/스트림 열기가 실패할 수 있어 일반 스트림으로 폴백한다.
    private ExifInterface readGalleryExif(Uri uri) {
        try {
            Uri original=MediaStore.setRequireOriginal(uri);
            InputStream in=getContentResolver().openInputStream(original);
            if(in!=null) {
                try {
                    ExifInterface ex=new ExifInterface(in);
                    AppLog.log(this,"PARK EXIF 원본 스트림(setRequireOriginal)으로 읽음");
                    return ex;
                } finally { in.close(); }
            }
            AppLog.log(this,"PARK EXIF 원본 스트림이 null — 일반 스트림으로 폴백");
        } catch(Throwable e) {
            AppLog.log(this,"PARK EXIF 원본 스트림 실패 — 일반 스트림으로 폴백",e);
        }
        try {
            InputStream in=getContentResolver().openInputStream(uri);
            if(in==null) {
                AppLog.log(this,"PARK EXIF 스트림 열기 실패 — GPS 없음으로 처리");
                return null;
            }
            try { return new ExifInterface(in); } finally { in.close(); }
        } catch(Throwable e) {
            AppLog.log(this,"PARK EXIF 일반 스트림 실패 — GPS 없음으로 처리",e);
            return null;
        }
    }
    // 좌표 유효성 (v1.1.11): 유한하고 위도 ±90·경도 ±180 범위 안일 때만 유효.
    private static boolean validCoord(double lat,double lng) {
        return Double.isFinite(lat) && Double.isFinite(lng)
            && Math.abs(lat)<=90.0 && Math.abs(lng)<=180.0;
    }
    // 촬영 파일에 EXIF GPS가 없을 때만 저장 순간의 실시간 위치를 받는다 (v1.1.10).
    // 카메라 촬영분 전용으로만 호출된다 — 갤러리 사진에 현재 위치를 붙이면 안 된다.
    // 새 외부 라이브러리 없이 프레임워크 LocationManager만 쓴다 (작업 스레드 전용).
    // v1.1.11 다듬기: lastKnown 채택 기준 강화(60초 이내 + 정확도 100m 이내),
    // 콜백이 null이어도 대기가 즉시 풀리게, 대략 위치(COARSE)만 허용된 경우
    // GPS 제공자 제외(SecurityException), API 30 미만에서는 제공자별 리스너 분리
    // (같은 리스너로 두 제공자에 걸면 앞선 GPS 등록이 덮였다).
    private double[] fetchLiveLocation() {
        if(!hasLocationPermission()) {
            AppLog.log(this,"PARK LIVE 위치 권한 없음 — 위치 없이 저장");
            return null;
        }
        LocationManager lm=(LocationManager)getSystemService(LOCATION_SERVICE);
        if(lm==null) {
            AppLog.log(this,"PARK LIVE LocationManager 없음 — 위치 없이 저장");
            return null;
        }
        boolean fine=checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;
        List<String> providers=new ArrayList<>();
        try {
            if(fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) providers.add(LocationManager.GPS_PROVIDER);
            if(lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) providers.add(LocationManager.NETWORK_PROVIDER);
        } catch(Throwable e) {
            AppLog.log(this,"PARK LIVE 위치 제공자 확인 실패 — 위치 없이 저장",e);
            return null;
        }
        if(providers.isEmpty()) {
            AppLog.log(this,"PARK LIVE 켜진 위치 제공자 없음(위치 꺼짐) — 위치 없이 저장");
            return null;
        }
        // 1) lastKnown — 60초 이내이고 정확도가 양호할 때만 채택한다.
        Location best=null;
        for(String p:providers) {
            try {
                Location l=lm.getLastKnownLocation(p);
                if(l==null) continue;
                long ageMs=(SystemClock.elapsedRealtimeNanos()-l.getElapsedRealtimeNanos())/1_000_000L;
                boolean accOk=!l.hasAccuracy() || l.getAccuracy()<=100f;
                if(ageMs<=60_000L && accOk && validCoord(l.getLatitude(),l.getLongitude())
                    && (best==null || l.getElapsedRealtimeNanos()>best.getElapsedRealtimeNanos())) best=l;
            } catch(SecurityException ignored) {}
        }
        if(best!=null) return liveResult(best,"lastKnown");
        AppLog.log(this,"PARK LIVE 쓸 만한 lastKnown 없음 — 단일 업데이트 요청");
        // 2) 단일 업데이트 — 최대 약 5초까지만 기다린다.
        CountDownLatch latch=new CountDownLatch(1);
        AtomicReference<Location> got=new AtomicReference<>();
        if(Build.VERSION.SDK_INT>=30) {
            List<CancellationSignal> signals=new ArrayList<>();
            AtomicInteger pending=new AtomicInteger(providers.size());
            for(String p:providers) {
                CancellationSignal cs=new CancellationSignal();
                signals.add(cs);
                try {
                    lm.getCurrentLocation(p,cs,Runnable::run,loc->{
                        if(loc!=null && validCoord(loc.getLatitude(),loc.getLongitude())) {
                            if(got.compareAndSet(null,loc)) latch.countDown();
                        }
                        // null 콜백이어도 남은 요청이 없으면 대기를 즉시 푼다.
                        if(pending.decrementAndGet()==0) latch.countDown();
                    });
                } catch(Throwable e) {
                    AppLog.log(this,"PARK LIVE getCurrentLocation 요청 실패 provider="+p,e);
                    if(pending.decrementAndGet()==0) latch.countDown();
                }
            }
            awaitLatch(latch);
            for(CancellationSignal cs:signals) { try { cs.cancel(); } catch(Throwable ignored) {} }
        } else {
            // API 28/29: 제공자마다 리스너를 따로 만든다 (같은 리스너 재사용 시
            // 나중 등록이 앞선 제공자 등록을 덮는 문제가 있었다).
            List<LocationListener> listeners=new ArrayList<>();
            for(String p:providers) {
                LocationListener listener=new LocationListener() {
                    @Override public void onLocationChanged(Location loc) {
                        if(loc!=null && validCoord(loc.getLatitude(),loc.getLongitude())) {
                            if(got.compareAndSet(null,loc)) latch.countDown();
                        }
                    }
                    @Override public void onStatusChanged(String provider,int status,Bundle extras) {}
                    @Override public void onProviderEnabled(String provider) {}
                    @Override public void onProviderDisabled(String provider) {}
                };
                listeners.add(listener);
                try { lm.requestSingleUpdate(p,listener,Looper.getMainLooper()); }
                catch(Throwable e) { AppLog.log(this,"PARK LIVE requestSingleUpdate 요청 실패 provider="+p,e); }
            }
            awaitLatch(latch);
            for(LocationListener l:listeners) { try { lm.removeUpdates(l); } catch(Throwable ignored) {} }
        }
        Location loc=got.get();
        if(loc!=null) return liveResult(loc,"singleUpdate");
        AppLog.log(this,"PARK LIVE 위치 수신 실패/타임아웃(약 5초) — 위치 없이 저장");
        return null;
    }
    private void awaitLatch(CountDownLatch latch) {
        try { latch.await(5,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    // 실시간 위치 수신 성공 기록 — 정확도와 위치 시각을 남긴다 (source=live로 구분).
    private double[] liveResult(Location loc,String how) {
        AppLog.log(this,"PARK LIVE 위치 수신 source=live how="+how+" provider="+loc.getProvider()
            +" lat="+loc.getLatitude()+" lng="+loc.getLongitude()
            +" accuracy="+(loc.hasAccuracy() ? loc.getAccuracy()+"m" : "없음")
            +" locTime="+loc.getTime());
        return new double[]{loc.getLatitude(),loc.getLongitude()};
    }
    // 좌표를 주소 문자열로 바꾼다 (작업 스레드에서만 호출). 실패하면 빈 문자열 —
    // 호출부는 주소 없이 좌표만 유지한다.
    private String reverseGeocode(Context ctx,double lat,double lng) {
        try {
            List<Address> list=new Geocoder(ctx,Locale.KOREA).getFromLocation(lat,lng,1);
            if(list!=null && !list.isEmpty()) {
                String line=list.get(0).getAddressLine(0);
                if(line!=null && !line.trim().isEmpty()) {
                    AppLog.log(ctx,"PARK GEO 주소 변환 성공 addr="+line.trim());
                    return line.trim();
                }
            }
            AppLog.log(ctx,"PARK GEO 주소 변환 결과 없음 (좌표만 유지)");
        } catch(Throwable e) {
            AppLog.log(ctx,"PARK GEO 주소 변환 실패 (좌표만 유지)",e);
        }
        return "";
    }
    private Bitmap decode(Uri uri,int max) throws java.io.IOException {
        ImageDecoder.Source source="file".equals(uri.getScheme())
            ? ImageDecoder.createSource(new File(uri.getPath())) : ImageDecoder.createSource(getContentResolver(),uri);
        return ImageDecoder.decodeBitmap(source,(dec,info,s)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            float ratio=Math.min(1f,(float)max/Math.max(w,h));
            dec.setTargetSize(Math.max(1,Math.round(w*ratio)),Math.max(1,Math.round(h*ratio)));
            dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }
    private void addPhoto(LinearLayout target,Bitmap bmp) {
        ImageView im=new ImageView(this);im.setImageBitmap(bmp);im.setContentDescription("주차 위치 사진");im.setAdjustViewBounds(true);
        im.setScaleType(ImageView.ScaleType.FIT_CENTER);im.setMaxHeight(dp(230));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(8);target.addView(im,p);
    }
    // 촬영/선택한 사진을 확인 절차 없이 OCR 후 바로 저장한다 (v1.1.6).
    // 제안 문구가 없거나 OCR이 실패해도 사진은 기본 문구로 저장한다.
    // gps는 EXIF에서 읽었거나(exif) 촬영 순간 실시간으로 받은(live) 좌표(없으면 null),
    // gpsSource는 그 출처 — 저장 단계까지 전달해 로그에 남긴다.
    // flowStart는 이 사진 흐름의 시작 시각 — 저장/초기화 경합 판정에 쓴다 (v1.1.11).
    private void autoSaveParking(Bitmap bmp,boolean fromWidget,double[] gps,String gpsSource,long flowStart) {
        // 진행 다이얼로그는 액티비티가 살아 있을 때만 띄운다. 재생성/종료 중이면
        // 띄우지 않고 저장만 진행한다 (v1.1.11 크래시 방지).
        AlertDialog progress=null;
        if(!isFinishing() && !isDestroyed()) {
            try {
                LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.HORIZONTAL);
                panel.setPadding(dp(24),dp(20),dp(24),dp(20));panel.setGravity(android.view.Gravity.CENTER_VERTICAL);
                ProgressBar spin=new ProgressBar(this);panel.addView(spin);
                TextView label=text("읽고 저장하는 중…",15,DARK,false);
                label.setPadding(dp(14),0,0,0);panel.addView(label);
                progress=new AlertDialog.Builder(this).setView(panel).setCancelable(false).create();
                progress.show();
            } catch(Throwable e) {
                AppLog.log(this,"PARK 진행 다이얼로그 표시 실패 (저장은 계속)",e);
                progress=null;
            }
        }
        progressDialog=progress;
        final String fallback="위치 텍스트 없음";
        try {
            TextRecognizer recognizer=TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build());
            recognizer.process(InputImage.fromBitmap(bmp,0))
                .addOnSuccessListener(t->{
                    String suggestion=ParkingText.suggest(t.getText());
                    String value=suggestion.isEmpty()?fallback:cap(suggestion,100);
                    AppLog.log(this,"PARK OCR 성공 label="+value);
                    executeSave(bmp,value,fromWidget,false,gps,gpsSource,flowStart);
                }).addOnFailureListener(e->{
                    AppLog.log(this,"PARK OCR 실패 — 기본 문구로 저장",e);
                    executeSave(bmp,fallback,fromWidget,true,gps,gpsSource,flowStart);
                }).addOnCompleteListener(t->recognizer.close());
        } catch(Exception e) {
            AppLog.log(this,"PARK OCR 시작 실패 — 기본 문구로 저장",e);
            executeSave(bmp,fallback,fromWidget,true,gps,gpsSource,flowStart);
        }
    }
    // 저장 작업을 앱 소유 executor에 등록한다. 콜백이 액티비티 종료 뒤에 와도
    // executor가 살아 있어 등록 자체가 실패하지 않지만, 만일을 위해 감싼다.
    private void executeSave(Bitmap bmp,String label,boolean fromWidget,boolean ocrFailed,double[] gps,String gpsSource,long flowStart) {
        try {
            App.worker().execute(()->saveParking(bmp,label,fromWidget,ocrFailed,gps,gpsSource,flowStart));
        } catch(Throwable e) {
            AppLog.log(this,"PARK 저장 작업 등록 실패",e);
            dismissProgress();
        }
    }
    // 1단계 저장 (v1.1.11): 사진·문구·좌표를 먼저 확정하고 위젯을 갱신해
    // 완료를 알린다. 주소 변환·지도 다운로드는 블로킹 네트워크 호출이라
    // 2단계 후속 작업(saveParkingFollowup)으로 미룬다 — 종전에는 이 둘이
    // 저장 앞에 있어 지하주차장처럼 신호가 약한 곳에서 저장이 1분 넘게
    // 지연되거나, 그 사이 프로세스가 정리되면 기록이 통째로 사라질 수 있었다.
    // 초기화와의 경합: Store.PARK_LOCK으로 직렬화하고, 흐름 시작 뒤에
    // 초기화가 있었으면(parking_reset_at > flowStart) 저장을 버린다.
    private void saveParking(Bitmap bmp,String label,boolean fromWidget,boolean ocrFailed,double[] gps,String gpsSource,long flowStart) {
        final Context ctx=getApplicationContext();
        final long now=System.currentTimeMillis();
        final File f=new File(ctx.getFilesDir(),"park-"+now+".jpg");
        boolean ok=false, aborted=false;
        long gen=-1;
        synchronized(Store.PARK_LOCK) {
            if(Store.prefs(ctx).getLong("parking_reset_at",0)>flowStart) {
                // 이 흐름이 시작된 뒤 초기화가 일어났다 — 기록을 되살리지 않는다.
                aborted=true;
            } else {
                String oldName=Store.prefs(ctx).getString("parking_photo","");
                File old=oldName!=null && oldName.matches("park-[0-9]+\\.jpg")
                    ? new File(ctx.getFilesDir(),oldName) : null;
                try {
                    try(FileOutputStream out=new FileOutputStream(f)) {
                        if(!bmp.compress(Bitmap.CompressFormat.JPEG,88,out)) throw new java.io.IOException("jpeg compress failed");
                        out.getFD().sync();
                    }
                    // 재압축으로 사라진 EXIF GPS를 우리가 저장하는 복사본에 다시 심는다 (best-effort).
                    if(gps!=null) {
                        try {
                            ExifInterface ex=new ExifInterface(f.getPath());
                            ex.setLatLong(gps[0],gps[1]);
                            ex.saveAttributes();
                            AppLog.log(ctx,"PARK 저장 복사본에 EXIF GPS 기록 완료");
                        } catch(Throwable e) {
                            AppLog.log(ctx,"PARK 저장 복사본 EXIF GPS 기록 실패 (저장은 계속)",e);
                        }
                    }
                    gen=Store.parkingGen(ctx)+1;
                    android.content.SharedPreferences.Editor ed=Store.prefs(ctx).edit()
                        .putString("parking",label).putString("parking_photo",f.getName())
                        .putLong("parking_at",now).putLong("parking_gen",gen)
                        .remove("parking_memo"); // 새 기록은 메모 없이 시작 (v1.1.16)
                    if(gps!=null) {
                        // 좌표는 Double.toString으로 정밀도를 유지해 문자열로 저장한다.
                        // 주소는 2단계에서 채우므로 일단 지워 둔다 (이전 주소 잔류 방지).
                        ed.putString("parking_lat",Double.toString(gps[0]));
                        ed.putString("parking_lng",Double.toString(gps[1]));
                        ed.remove("parking_addr");
                    } else {
                        // 새 사진에 GPS가 없으면 이전 기록의 좌표·주소가 남지 않게 반드시 지운다.
                        ed.remove("parking_lat").remove("parking_lng").remove("parking_addr");
                    }
                    ok=ed.commit();
                    if(ok) {
                        if(old!=null && !old.equals(f)) old.delete();
                        // GPS가 없으면 이전 지도 캐시도 남지 않게 지운다.
                        if(gps==null) Store.parkingMapFile(ctx).delete();
                    }
                } catch(Exception e) {
                    AppLog.log(ctx,"PARK SAVE 1단계 실패",e);
                    ok=false;
                }
                if(!ok) f.delete();
            }
        }
        final boolean saved=ok, skipped=aborted;
        final long savedGen=gen;
        AppLog.log(ctx,"PARK SAVE label=" + label + " ok=" + saved + " skipped=" + skipped
            + " fromWidget=" + fromWidget + " ocrFailed=" + ocrFailed
            + " gps=" + (gps!=null ? gps[0]+","+gps[1] : "없음")
            + " gpsSource=" + (gpsSource!=null ? gpsSource : "없음")
            + " gen=" + savedGen);
        if(saved) {
            Widgets.refreshPark(ctx);
            if(gps!=null) {
                // 2단계 후속: 주소·지도를 채운다. 실패해도 1단계 기록은 유지된다.
                try { App.worker().execute(()->saveParkingFollowup(ctx,f.getName(),savedGen,gps)); }
                catch(Throwable e) { AppLog.log(ctx,"PARK SAVE 후속 작업 등록 실패",e); }
            }
        }
        runOnUiThread(()->{
            dismissProgress();
            if(isDestroyed() || isFinishing()) return;
            if(skipped) {
                message("초기화된 뒤라 저장하지 않았어요.");
                if(fromWidget) { parkFromWidget=false; finish(); }
                else parking();
                return;
            }
            if(!saved) { message("저장에 실패했어요. 다시 시도해주세요."); return; }
            if(ocrFailed) message("글자를 읽지 못해 사진만 저장했어요. 위치 텍스트는 주차 화면에서 고칠 수 있어요.");
            else message("주차 위치를 저장했어요.");
            if(fromWidget) {
                // 위젯에서 들어온 촬영: 저장 후 홈 화면으로 복귀해 갱신된 위젯을 바로 보여준다.
                parkFromWidget=false;
                finish();
            } else {
                parking();
            }
        });
    }
    // 2단계 후속 (v1.1.11): 주소 변환과 정적 지도 캐시를 채우고 위젯을 다시
    // 갱신한다. 그 사이 초기화나 새 저장이 일어나 기록 세대(gen)가 바뀌었으면
    // 결과는 버린다 — 옛 작업이 새 기록에 주소·지도를 붙이는 것을 막는다.
    // 지도는 임시 파일에 먼저 쓰고 세대 확인 후 rename으로 교체한다.
    private void saveParkingFollowup(Context ctx,String photoName,long gen,double[] gps) {
        String addr=reverseGeocode(ctx,gps[0],gps[1]);
        boolean applied=false;
        if(!addr.isEmpty()) {
            synchronized(Store.PARK_LOCK) {
                if(Store.parkingGen(ctx)==gen
                    && photoName.equals(Store.prefs(ctx).getString("parking_photo",""))) {
                    applied=Store.prefs(ctx).edit().putString("parking_addr",addr).commit();
                }
            }
            if(!applied) AppLog.log(ctx,"PARK SAVE 후속 주소 버림 (기록 세대 변경 gen="+gen+")");
        }
        boolean mapApplied=false;
        try {
            Bitmap map=StaticMap.fetch(gps[0],gps[1]);
            if(map==null) AppLog.log(ctx,"PARK MAP 다운로드 실패 reason="+StaticMap.lastError);
            if(map!=null) {
                File tmp=Store.parkingMapTempFile(ctx);
                boolean written=false;
                try(FileOutputStream mout=new FileOutputStream(tmp)) {
                    written=map.compress(Bitmap.CompressFormat.PNG,100,mout);
                    mout.getFD().sync();
                }
                map.recycle();
                if(written) {
                    synchronized(Store.PARK_LOCK) {
                        if(Store.parkingGen(ctx)==gen
                            && photoName.equals(Store.prefs(ctx).getString("parking_photo",""))) {
                            mapApplied=tmp.renameTo(Store.parkingMapFile(ctx));
                        }
                    }
                    if(!mapApplied) tmp.delete();
                }
            }
        } catch(Throwable e) {
            AppLog.log(ctx,"PARK SAVE 후속 지도 생성 실패 (기록은 유지)",e);
        }
        AppLog.log(ctx,"PARK SAVE 후속 완료 gen="+gen
            +" addr="+(addr.isEmpty() ? "없음" : addr)
            +" map="+(mapApplied ? "있음" : "없음"));
        if(applied || mapApplied) Widgets.refreshPark(ctx);
    }
    // 지도 재시도 (v1.1.14): 좌표는 있는데 지도 파일이 없으면(후속 다운로드
    // 실패 등) 앱을 열 때 다시 받아온다. 영영 안 붙던 문제를 막기 위한 것으로,
    // 마지막 시도 후 5분이 지나야 다시 시도한다. 성공하면 위젯도 갱신한다.
    private void maybeRetryParkingMap() {
        try {
            android.content.SharedPreferences p=Store.prefs(this);
            String photo=p.getString("parking_photo","");
            if(photo==null || photo.isEmpty()) return;
            if(Store.parkingMapFile(this).isFile()) return;
            String latS=p.getString("parking_lat",""), lngS=p.getString("parking_lng","");
            if(latS==null || lngS==null || latS.isEmpty() || lngS.isEmpty()) return;
            final double la=Double.parseDouble(latS), ln=Double.parseDouble(lngS);
            if(!Double.isFinite(la) || !Double.isFinite(ln)
                || Math.abs(la)>90.0 || Math.abs(ln)>180.0) return;
            long now=System.currentTimeMillis();
            if(now-p.getLong("parking_map_retry_at",0) < 5*60_000L) return;
            p.edit().putLong("parking_map_retry_at",now).apply();
            final long gen=Store.parkingGen(this);
            final String photoName=photo;
            final Context ctx=getApplicationContext();
            AppLog.log(this,"PARK MAP 재시도 시작");
            App.worker().execute(()->{
                try {
                    Bitmap map=StaticMap.fetch(la,ln);
                    if(map==null) {
                        AppLog.log(ctx,"PARK MAP 재시도 실패 reason="+StaticMap.lastError);
                        return;
                    }
                    File tmp=Store.parkingMapTempFile(ctx);
                    boolean written=false;
                    try(FileOutputStream mout=new FileOutputStream(tmp)) {
                        written=map.compress(Bitmap.CompressFormat.PNG,100,mout);
                        mout.getFD().sync();
                    }
                    map.recycle();
                    boolean applied=false;
                    if(written) {
                        synchronized(Store.PARK_LOCK) {
                            if(Store.parkingGen(ctx)==gen
                                && photoName.equals(Store.prefs(ctx).getString("parking_photo",""))) {
                                applied=tmp.renameTo(Store.parkingMapFile(ctx));
                            }
                        }
                        if(!applied) tmp.delete();
                    }
                    AppLog.log(ctx,"PARK MAP 재시도 "+(applied ? "성공" : "버려짐 (기록 변경됨)"));
                    if(applied) Widgets.refreshPark(ctx);
                } catch(Throwable e) {
                    AppLog.log(ctx,"PARK MAP 재시도 오류",e);
                }
            });
        } catch(Throwable ignored) {}
    }
    private EditText edit(String value,String hint,boolean multi) {
        EditText e=new EditText(this);e.setText(value);e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (multi ? InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES : 0));
        e.setMinLines(multi?3:1);e.setMaxLines(multi?10:1);return e;
    }
    private void message(String t){Toast.makeText(this,t,Toast.LENGTH_SHORT).show();}
    private static String cap(String s,int n){return s.length()<=n?s:s.substring(0,n);}
}
