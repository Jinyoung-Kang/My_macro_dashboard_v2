package com.macrodash.feature.paper;

import java.util.ArrayList;
import java.util.List;

/**
 * 알림 글이 텔레그램 MarkdownV2로 받아들여질 모양인지 보는 시험 도우미(Bot API 'MarkdownV2 style'의 규칙 가운데 이 저장소가 쓰는 굵은 글씨·인용·링크). 서식이 틀려도
 * {@link PaperTelegram}이 평문으로 다시 보내므로(HTTP 400) 글자를 견주는 시험만으로는 서식이 빠진 채 나가는 것을 알 수 없습니다.
 */
public final class MarkdownV2Check {

    private static final String SPECIAL = "_[]()~`>#+-=|{}.!";

    private MarkdownV2Check() {
    }

    /** 틀린 곳(줄 번호와 글자) — 없으면 빈 목록. */
    public static List<String> problems(String text) {
        List<String> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (int n = 0; n < lines.length; n++) {
            String line = lines[n];
            boolean bold = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '\\') {
                    i++;
                    if (i >= line.length()) {
                        out.add((n + 1) + ": 줄 끝의 역슬래시");
                    }
                } else if (c == '*') {
                    bold = !bold;
                } else if (c == '>' && i == 0) {
                    continue;
                } else if (c == '[') {
                    int close = line.indexOf("](", i);
                    int end = close < 0 ? -1 : closing(line, close + 2);
                    if (end < 0) {
                        out.add((n + 1) + ": 닫히지 않은 링크");
                    } else {
                        i = end;
                    }
                } else if (SPECIAL.indexOf(c) >= 0) {
                    out.add((n + 1) + ": 이스케이프하지 않은 '" + c + "' — " + line);
                }
            }
            if (bold) {
                out.add((n + 1) + ": 한 줄 안에서 닫히지 않은 굵은 글씨 — " + line);
            }
        }
        if (text.contains("\n\n\n") || !text.equals(text.strip())) {
            out.add("빈 줄이 겹치거나 앞뒤에 빈 줄이 있음");
        }
        return out;
    }

    private static int closing(String line, int from) {
        for (int i = from; i < line.length(); i++) {
            if (line.charAt(i) == '\\') {
                i++;
            } else if (line.charAt(i) == ')') {
                return i;
            }
        }
        return -1;
    }
}
