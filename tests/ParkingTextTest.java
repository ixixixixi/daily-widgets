package com.dot.dailywidgets;
public final class ParkingTextTest {
    static void expect(String input,String expected){
        String got=ParkingText.suggest(input);
        if(!got.equals(expected)) throw new AssertionError(input+" expected: "+expected+" got: "+got);
    }
    public static void main(String[] args) {
        expect("B2\nC17","B2 · C17");
        expect("지하 2층\nC - 17","지하2층 · C-17");
        expect("3F   21-A","3F · 21-A");
        expect("B2 B2 C17 C17","B2 · C17");
        expect("",""); expect(null,"");
        expect("  \n동쪽 출입구\n추가 안내","동쪽 출입구");
        // v1.1.4 폴백 기준: 2글자 이상 + 한글 또는 숫자 포함인 줄만 제안.
        expect("X","");            // 한 글자 영문 — 제안 안 함
        expect("A","");            // 한 글자 영문
        expect("!","");            // 기호 한 글자
        expect("동","");           // 한 글자 한글도 길이 미달로 제안 안 함
        expect("HELLO","");        // 한글·숫자 없는 영문 단어는 제안 안 함
        expect("!\n  \n","");      // 기호·공백뿐인 줄만 있으면 빈 문자열
        expect("X\n동쪽 출입구","동쪽 출입구"); // 무의미한 첫 줄은 건너뛰고 의미 있는 다음 줄 제안
        expect("주차장 입구","주차장 입구");     // 한글 문구 폴백은 유지
        expect("12","12");         // 경계: 숫자만 2글자도 기준(길이+숫자)을 충족해 제안함
        // v1.1.11 회귀 케이스: 구역/기둥 번호가 2~3자리여도 잘리지 않아야 한다.
        expect("12구역","12구역");   // 종전에는 "2구역"으로 잘렸음
        expect("123구역","123구역");
        expect("17기둥","17기둥");
        expect("12 기둥","12기둥");
        // v1.1.11 회귀 케이스: 공백 매칭이 줄 경계를 넘으면 안 된다.
        expect("B\n2","");          // 종전에는 \s*가 \n을 넘어 "B2"로 결합됐음
        expect("3\nF","");          // 종전에는 "3F"로 결합됐음
        System.out.println("22 parking parser checks passed");
    }
}
