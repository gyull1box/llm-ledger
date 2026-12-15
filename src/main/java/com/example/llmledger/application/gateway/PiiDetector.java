package com.example.llmledger.application.gateway;

import java.util.regex.Pattern;

final class PiiDetector {
    static final Pattern PLACEHOLDER = Pattern.compile("<(?:PHONE|EMAIL|RRN|ACCOUNT|API_KEY|CAR_NUMBER|NAME|ORG|QUASI|ADDRESS|ID|LINK|PASSWORD|HOST|ORDER_ID|PATH|TABLE|COLUMN|DATABASE)_[0-9]{1,9}>");
    static final int MAX_PLACEHOLDER_LENGTH = "<CAR_NUMBER_123456789>".length();
    private static final String NAME_CONTEXT =
        "(?<![\\p{L}\\p{N}_])(?:(?:고객명|담당자명|성명|이름|지원자명|추천인명)[ \\t]*[:：=][ \\t]*"
            + "|(?:고객|지원자|담당자|추천인)[ \\t]+(?=[가-힣]{2,5}[ \\t]*\\([ \\t]*"
            + "(?:\\d{6}-[1-8]\\d{6}|010-\\d{4}-\\d{4})))";
    private static final String FIELD_START = "(?<![\\p{L}\\p{N}_])";
    private static final String FIELD_SEPARATOR = "[ \\t]*[:：=][ \\t]*";
    private static final String EMAIL_VALUE = "[A-Za-z0-9_.!#$%&'*+/=?^{|}~-]{1,64}@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+";
    private static final String CONFIG_FIELD = "(?m:^[ \\t]*(?:[a-z0-9_.-]+[._-])?";
    private static final String CONFIG_SEPARATOR = "[ \\t]*[:：=][ \\t]*+";

    private static final String STANDARD_TAG = "\\[(?:PII|REDACTED)_[A-Z0-9_]+]";

    // Specific formats precede the ambiguous bank account shape.
    static final Pattern SENSITIVE = Pattern.compile(
        "(?<DBURL>(?<![\\w-])(?:(?:jdbc|r2dbc):[\\w:-]+:|(?:postgres(?:ql)?|mysql|mariadb|redis|rediss|mongodb(?:\\+srv)?|amqp|sqlserver):)//[^\\s<>\"'\\x60]+)"
        + "|(?<APIKEY>(?<![\\w-])sk-[A-Za-z0-9_-]{8,})"
        + "|" + CONFIG_FIELD + "password" + CONFIG_SEPARATOR + "(?!(?:<PASSWORD_[0-9]+>|" + STANDARD_TAG + ")\\h*$)(?<PASSWORD>\\S[^\\r\\n]*))"
        + "|" + CONFIG_FIELD + "host" + CONFIG_SEPARATOR + "(?!(?:<HOST_[0-9]+>|" + STANDARD_TAG + ")(?=\\s|$))(?<HOST>\\S+))"
        + "|(?<PRIVATEIP>(?<![.\\d])(?:10\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[01])|192\\.168)\\.\\d{1,3}\\.\\d{1,3}(?![.\\d]))"
        + "|" + FIELD_START + "(?:authorization\\h*:\\h*bearer\\h+|(?:api[_ -]?key|secret|access[_ -]?token|refresh[_ -]?token|token|토큰|인증키|비밀번호|password)"
        + "(?:[\"']?\\h*[:=：]\\h*+|\\h++(?=[\\w./+=-]*[0-9])(?=[\\w./+=-]*[a-z])))"
        + "(?<SECRET>\"[^\"\\r\\n]+\"|'[^'\\r\\n]+'|\u0060[^\u0060\\r\\n]+\u0060|(?!" + STANDARD_TAG + "(?=[\\s,;]|$)|<|sk-[a-z0-9_-]{8})[^\\s,;<>\"'\\x60]+)"
        + "|(?<RANDOMID>(?<![\\w-])(?=[A-Za-z0-9_-]{24,128}(?![\\w-]))(?=[A-Za-z0-9_-]{0,127}\\d)(?=[A-Za-z0-9_-]{0,127}[A-Za-z])[A-Za-z0-9_-]{24,128}(?![\\w-]))"
        + "|" + FIELD_START + "(?:[a-z0-9_.-]+[._-])?e-?mail" + FIELD_SEPARATOR + "(?<LABELEDEMAIL>" + EMAIL_VALUE + ")"
        + "|(?<EMAIL>(?<![A-Za-z0-9_.!#$%&'*+/=?^{|}~-])" + EMAIL_VALUE + ")"
        + "|(?<PHONE>(?<!\\d)(?<!\\d-)(?:0\\d{1,2}-\\d{3,4}|1[568]\\d{2})-\\d{4}(?!\\d|-\\d))"
        + "|(?<RRN>(?<!\\d)\\d{6}-[1-8]\\d{6}(?!\\d))"
        + "|" + FIELD_START + "(?<CARNUMBER>\\d{2,3}[가-힣]\\d{4})"
        + "(?=(?:에서|으로|에게|이라|이며|이고|이면|인|은|는|이|가|을|를|의|과|와|도|로)?(?![\\p{L}\\p{N}_]))"
        + "|" + FIELD_START + "(?:연락처|휴대전화(?:[ \\t]*번호)?|휴대폰(?:[ \\t]*번호)?|전화번호)"
        + FIELD_SEPARATOR + "(?<LABELEDPHONE>010(?:\\d{8}|[ \\t]+\\d{4}[ \\t]+\\d{4}))(?!\\d)"
        + "|" + FIELD_START + "(?:주민등록번호|주민번호)" + FIELD_SEPARATOR
        + "(?<LABELEDRRN>\\d{6}[1-8]\\d{6})(?!\\d)"
        + "|(?<ACCOUNT>(?<!\\d)(?!(?:19|20)\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?![\\d-]))"
        + "\\d{2,6}-\\d{2,6}-\\d{2,8}(?:-\\d{1,6})?(?!\\d))"
        + "|" + NAME_CONTEXT + "(?<NAME>[가-힣]{2,5})(?![\\p{L}\\p{N}_])"
        + "|" + FIELD_START + "(?<HONORIFIC>[가-힣]{2,5})(?=\\h+(?:고객|회원|신청자|예약자|지원자)님\\h*[(（])"
        + "|" + FIELD_START + "(?:성명|이름|고객명)(?:은|이)\\h+(?!(?:알파벳|초성)\\h|(?:가명|익명|예시|샘플|테스트)(?:인|자)?(?:이고|이며|입니다|\\s))"
        + "(?<NAMED>[가-힣]{2,5}?)(?=(?:인|이고|이며|입니다)?(?:\\s|[.,(]|$))"
        + "|(?m:^[ \\t]*(?:회사명|직장명|고객사명|학교명|프로젝트명)[ \\t]*[:：=][ \\t]*"
        + "(?<ORG>[\\p{L}][\\p{L} .·&()_-]{0,78}[\\p{L}])[ \\t]*(?=$))"
        + "|" + FIELD_START + "고객사명" + FIELD_SEPARATOR
        + "(?<INLINEORG>[\\p{L}\\p{N}][\\p{L}\\p{N} .·&()_-]{0,79}?)(?=[ \\t]*[,;\\r\\n]|[ \\t]*$)"
        + "|(?<QUASI>(?<!\\d)(?:19\\d{2}|20\\d{2}|\\d{2})년생[ \\t]+\\d{2}학번(?![\\d]))"
        + "|(?<QUASIRESIDENCE>(?<!\\d)(?:19\\d{2}|20\\d{2}|\\d{2})년생[ \\t]+"
        + "[가-힣]{2,8}[ \\t]+[가-힣]{2,8}(?:구|시|군))(?=[ \\t]+거주)"
        + "|이름(?:은|이)[ \\t]+(?:알파벳|초성)[ \\t]+(?<INITIAL>[A-Za-zㄱ-ㅎ])(?=(?:으)?로[ \\t]+시작)"
        + "|" + FIELD_START + "(?:사번|학번)" + FIELD_SEPARATOR
        + "(?<ID>(?=[A-Za-z0-9_-]{0,31}\\d)[A-Za-z0-9][A-Za-z0-9_-]{2,31})(?![A-Za-z0-9_-])"
        + "|" + FIELD_START + "(?:포트폴리오(?:[ \\t]*URL)?|개인(?:[ \\t]*홈페이지)?[ \\t]*URL|SNS(?:[ \\t]*계정)?|GitHub)"
        + FIELD_SEPARATOR + "(?<LINK>(?:(?:https?://|(?:www\\.)?[A-Za-z0-9.-]+\\.[A-Za-z]{2,}/)"
        + "[^\\s,;<>\"\\x60]+|@[A-Za-z0-9_.-]{2,64}))(?![\\p{L}\\p{N}_])"
        + "|" + FIELD_START + "(?:(?:(?:자택|배송)[ \\t]*)?주소|거주지)" + FIELD_SEPARATOR
        + "(?<ADDRESS>[가-힣][가-힣0-9.() \\t-]{1,118}[가-힣0-9)])(?=[ \\t]*(?:[,;\\r\\n]|$))",
        Pattern.CASE_INSENSITIVE);

    // Java regex named groups do not permit underscores.
    static final String[] TYPES = {"APIKEY", "EMAIL", "PHONE", "RRN", "ACCOUNT", "NAME", "ORG",
        "QUASI", "QUASIRESIDENCE", "INITIAL", "ID", "LINK", "ADDRESS", "LABELEDPHONE", "LABELEDRRN",
        "CARNUMBER", "INLINEORG", "LABELEDEMAIL", "PASSWORD", "HOST", "DBURL", "SECRET", "PRIVATEIP", "RANDOMID", "HONORIFIC", "NAMED"};

    private PiiDetector() {}
}
