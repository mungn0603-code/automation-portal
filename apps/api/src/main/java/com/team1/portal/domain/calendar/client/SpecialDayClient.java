package com.team1.portal.domain.calendar.client;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

@Component
public class SpecialDayClient {
    private static final String ENDPOINT =
            "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService/getRestDeInfo";
    private static final int PAGE_SIZE = 100;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    // 인증키는 URL 쿼리 값으로 한 번만 인코딩하고 요청·응답 원문을 노출하지 않는다.
    public Map<LocalDate, String> fetch(YearMonth month, String serviceKey) {
        var request = HttpRequest.newBuilder(requestUri(month, serviceKey))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw invalidResponse();
            }
            return parse(response.body(), month);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw invalidResponse();
        } catch (IOException exception) {
            throw invalidResponse();
        }
    }

    // 공공데이터포털의 디코딩 인증키를 서비스 요청 형식으로 변환한다.
    private URI requestUri(YearMonth month, String serviceKey) {
        return UriComponentsBuilder.fromUriString(ENDPOINT)
                .queryParam("ServiceKey", "{key}")
                .queryParam("solYear", month.getYear())
                .queryParam("solMonth", String.format(Locale.ROOT, "%02d", month.getMonthValue()))
                .queryParam("pageNo", 1)
                .queryParam("numOfRows", PAGE_SIZE)
                .encode()
                .buildAndExpand(serviceKey)
                .toUri();
    }

    // 성공한 전체 월 응답에서 실제 휴일만 날짜별로 모은다.
    static Map<LocalDate, String> parse(byte[] response, YearMonth month) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            var root = parser.parse(new ByteArrayInputStream(response)).getDocumentElement();
            if (!"response".equals(root.getTagName())
                    || !"00".equals(text(element(root, "header"), "resultCode"))) {
                throw invalidResponse();
            }

            var body = element(root, "body");
            int totalCount = Integer.parseInt(text(body, "totalCount"));
            var items = body.getElementsByTagName("item");
            if (totalCount < 0 || totalCount > PAGE_SIZE || totalCount != items.getLength()) {
                throw invalidResponse();
            }
            var namesByDate = new HashMap<LocalDate, TreeSet<String>>();
            for (int i = 0; i < items.getLength(); i++) {
                var item = (Element) items.item(i);
                var date = LocalDate.parse(text(item, "locdate"), DateTimeFormatter.BASIC_ISO_DATE);
                String isHoliday = text(item, "isHoliday");
                String name = text(item, "dateName");
                if (!YearMonth.from(date).equals(month) || name.isBlank()
                        || (!"Y".equals(isHoliday) && !"N".equals(isHoliday))) {
                    throw invalidResponse();
                }
                if ("Y".equals(isHoliday)) {
                    namesByDate.computeIfAbsent(date, ignored -> new TreeSet<>()).add(name);
                }
            }
            var holidays = new HashMap<LocalDate, String>();
            namesByDate.forEach((date, names) -> {
                String name = String.join(" / ", names);
                if (name.length() > 255) {
                    throw invalidResponse();
                }
                holidays.put(date, name);
            });
            return Map.copyOf(holidays);
        } catch (ParserConfigurationException | SAXException | IOException
                 | java.time.DateTimeException | NumberFormatException exception) {
            throw invalidResponse();
        }
    }

    // 누락되거나 중복된 필수 엘리먼트를 부분 성공으로 처리하지 않는다.
    private static Element element(Element parent, String name) {
        var nodes = parent.getElementsByTagName(name);
        if (nodes.getLength() != 1) {
            throw invalidResponse();
        }
        return (Element) nodes.item(0);
    }

    // 지정한 필수 값의 앞뒤 공백을 제거한다.
    private static String text(Element parent, String name) {
        return element(parent, name).getTextContent().strip();
    }

    // 인증키와 공급자 원문이 없는 고정 오류를 반환한다.
    private static IllegalStateException invalidResponse() {
        return new IllegalStateException("특일 API에서 완전한 월별 공휴일 응답을 받지 못했습니다.");
    }
}
