package com.dot.dailywidgets;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

final class ParkingText {
    // v1.1.11 정규식 수정 (3자 검수 지적):
    //  - 공백 매칭을 \s*에서 [ \t]*로 제한해 줄 경계(\n)를 넘어 토큰이 결합되지 않게 한다
    //    (예: "B\n2"가 "B2"로 읽히던 문제).
    //  - 구역/기둥 앞 번호를 \d{1,3}까지 허용해 "12구역"이 "2구역"으로 잘리지 않게 한다.
    private static final Pattern CODES=Pattern.compile(
        "(?<![A-Z0-9])(?:B[ \\t]*0?[1-9]\\d?(?:[ \\t]*F)?|L[ \\t]*[1-9]\\d?|[1-9]\\d?[ \\t]*F|[A-Z][ \\t]*[-–][ \\t]*\\d{1,3}|[A-Z][ \\t]*\\d{1,3}|\\d{1,3}[ \\t]*[-–][ \\t]*[A-Z])(?![A-Z0-9])|(?:지하|지상)[ \\t]*\\d{1,2}[ \\t]*층?|\\d{1,2}[ \\t]*층|(?:\\d{1,3}|[A-Z][ \\t]*[-–][ \\t]*\\d{1,3}|[A-Z0-9])[ \\t]*(?:구역|기둥)", Pattern.UNICODE_CASE);
    static String suggest(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String input=text.toUpperCase(Locale.ROOT);
        Matcher m=CODES.matcher(input);
        LinkedHashSet<String> tokens=new LinkedHashSet<>();
        while(m.find() && tokens.size()<5) tokens.add(m.group().replaceAll("\\s+","").replace('–','-'));
        if(!tokens.isEmpty()) return String.join(" · ",tokens);
        for (String line : text.split("\n")) {
            String v=line.trim();
            if(isMeaningful(v)) return v.substring(0,Math.min(70,v.length()));
        }
        return "";
    }
    // 폴백 제안 기준 (v1.1.4): 패턴이 안 잡힌 경우에만 쓰이며, 의미 있는 줄만 제안한다.
    // 조건: trim 후 2글자 이상 AND 한글 음절(가-힣) 또는 숫자를 1개 이상 포함.
    // 이 기준에 못 미치는 줄(한 글자, 기호·공백뿐, 한글·숫자 없는 영문만 등)은
    // 건너뛰고, 끝까지 없으면 빈 문자열을 반환해 다이얼로그가 직접 입력을 안내하게 한다.
    private static boolean isMeaningful(String v) {
        if (v.length()<2) return false;
        for (int i=0;i<v.length();i++) {
            char ch=v.charAt(i);
            if ((ch>='가' && ch<='힣') || (ch>='0' && ch<='9')) return true;
        }
        return false;
    }
}
