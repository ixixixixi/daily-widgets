package com.dot.dailywidgets;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

// 주차 위치의 정적 지도 이미지를 OpenStreetMap 타일로 합성한다 (v1.1.9).
// 구글 정적 지도는 API 키가 필요해 쓰지 않는다. API 키 없는 OSM 타일을
// 줌 16으로 3x2장 받아 붙이고 중앙에 핀과 출처 표기를 그린다.
// 네트워크를 쓰므로 반드시 작업 스레드에서만 호출할 것 (위젯 업데이트 중 호출 금지).
// 타일을 하나도 못 받으면 null — 호출부는 지도 없이 저장한다.
final class StaticMap {
    private static final int ZOOM=16, TILE=256, COLS=3, ROWS=2;
    // 전체 제한 시간 (v1.1.11): 타일을 순차로 받다가 신호가 약한 곳에서
    // 수십 초씩 묶이지 않게 총 8초를 넘기면 그때까지 받은 타일로 마감한다.
    private static final long DEADLINE_MS=8000;
    // 마지막 실패 사유 (v1.1.14): 호출부가 로그에 남길 수 있게 한다.
    static volatile String lastError=null;
    static Bitmap fetch(double lat,double lng) {
        lastError=null;
        // 좌표 유효성: 유한하지 않거나 Web Mercator 범위 밖이면 지도를 만들지 않는다.
        if(!Double.isFinite(lat) || !Double.isFinite(lng)
            || Math.abs(lat)>85.0511 || Math.abs(lng)>180.0) { lastError="좌표 범위 밖"; return null; }
        long start=System.currentTimeMillis();
        int w=COLS*TILE, h=ROWS*TILE; // 768x512 — 긴 변 800px 이하
        double scale=TILE*Math.pow(2,ZOOM);
        double gx=(lng+180.0)/360.0*scale;
        double latRad=Math.toRadians(lat);
        double gy=(1.0-Math.log(Math.tan(latRad)+1.0/Math.cos(latRad))/Math.PI)/2.0*scale;
        double left=gx-w/2.0, top=gy-h/2.0;
        int n=1<<ZOOM;
        Bitmap canvas=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas cv=new Canvas(canvas);
        cv.drawColor(Color.rgb(0xe6,0xe6,0xe6)); // 타일이 없는 자리 배경
        int tx0=(int)Math.floor(left/TILE), tx1=(int)Math.floor((left+w-1)/TILE);
        int ty0=(int)Math.floor(top/TILE), ty1=(int)Math.floor((top+h-1)/TILE);
        int got=0;
        boolean tried=false;
        outer:
        for(int ty=ty0; ty<=ty1; ty++) {
            if(ty<0 || ty>=n) continue;
            for(int tx=tx0; tx<=tx1; tx++) {
                long remain=DEADLINE_MS-(System.currentTimeMillis()-start);
                if(remain<=0) break outer;
                int wrapped=((tx%n)+n)%n;
                Bitmap tile=downloadTile(wrapped,ty,remain);
                if(tile==null) {
                    // 첫 타일부터 실패하면 연결 자체가 안 되는 것으로 보고 조기 중단한다.
                    if(!tried) { if(lastError==null) lastError="첫 타일 연결 실패"; canvas.recycle(); return null; }
                    continue;
                }
                tried=true;
                cv.drawBitmap(tile,(float)(tx*TILE-left),(float)(ty*TILE-top),null);
                tile.recycle();
                got++;
            }
        }
        if(got==0) { if(lastError==null) lastError="타일 수신 실패 (제한 시간 초과 등)"; canvas.recycle(); return null; }
        drawPin(cv,w/2f,h/2f);
        drawAttribution(cv,w,h);
        return canvas;
    }
    private static Bitmap downloadTile(int x,int y,long remainMs) {
        // 타일당 제한은 전체 남은 시간 안에서만 쓴다 (최대 6초, 최소 1초).
        int timeout=(int)Math.max(1000L,Math.min(6000L,remainMs));
        HttpURLConnection conn=null;
        try {
            URL url=new URL("https://tile.openstreetmap.org/"+ZOOM+"/"+x+"/"+y+".png");
            conn=(HttpURLConnection)url.openConnection();
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(timeout);
            // OSM 타일 정책: 앱을 식별할 수 있는 User-Agent가 필요하다.
            conn.setRequestProperty("User-Agent","DailyWidgets/1.1.20 (personal Android widget; parking static map)");
            int code=conn.getResponseCode();
            if(code!=200) { lastError="HTTP "+code; return null; }
            try(InputStream in=conn.getInputStream()) {
                Bitmap b=BitmapFactory.decodeStream(in);
                if(b==null) lastError="타일 이미지 해석 실패";
                return b;
            }
        } catch(Throwable e) {
            lastError=e.getClass().getSimpleName()+(e.getMessage()!=null ? ": "+e.getMessage() : "");
            return null;
        } finally {
            if(conn!=null) conn.disconnect();
        }
    }
    // 중앙 핀: 물방울 모양(원+삼각형) 빨간 핀에 흰 중심점.
    private static void drawPin(Canvas cv,float cx,float cy) {
        Paint fill=new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.rgb(0xd4,0x3d,0x2a));
        float headY=cy-16;
        cv.drawCircle(cx,headY,13,fill);
        Path tri=new Path();
        tri.moveTo(cx-9,headY+7);
        tri.lineTo(cx+9,headY+7);
        tri.lineTo(cx,cy+2);
        tri.close();
        cv.drawPath(tri,fill);
        Paint dot=new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(Color.WHITE);
        cv.drawCircle(cx,headY,5.5f,dot);
    }
    // OSM 라이선스 표기 (타일 사용 조건).
    private static void drawAttribution(Canvas cv,int w,int h) {
        Paint text=new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.rgb(0x44,0x44,0x44));
        text.setTextSize(17);
        String label="© OpenStreetMap contributors";
        float tw=text.measureText(label);
        Paint bg=new Paint();
        bg.setColor(Color.argb(170,255,255,255));
        cv.drawRect(w-tw-14,h-26,w,h,bg);
        cv.drawText(label,w-tw-7,h-7,text);
    }
}
