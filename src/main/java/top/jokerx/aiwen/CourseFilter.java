package top.jokerx.aiwen;

import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CourseFilter {
    private static final Pattern TERM = Pattern.compile("^(?:20)?(\\d{2})\\s*([寒春暑夏秋冬])");
    private static final Pattern NUMBER = Pattern.compile("(?:[-—–−]\\s*(\\d{1,3})|第?\\s*(\\d{1,3})\\s*[讲节次])$");
    private static final Pattern TRAILING_PARENS = Pattern.compile("\\s*\\([^()]*\\)$");
    private static final Pattern GREEK_SUFFIX = Pattern.compile("[αβ]\\d*$");
    private static final Pattern OFFICIAL_YEAR = Pattern.compile("^20\\d{4}(?=\\d)");
    private static final Pattern TITLE_YEAR_PREFIX = Pattern.compile("^20(?=\\d{2}[寒春暑夏秋冬])");
    private static final Pattern GROUP_YEAR_PREFIX = Pattern.compile("(^|、)20[0-9]{4}(?=[0-9])");
    static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final DateTimeFormatter ROW_DATE = DateTimeFormatter.ofPattern("MM-dd  HH:mm");

    final String[] labels;
    final String search;
    final String heading;
    final String details;
    final String dateText;
    final int design;
    private final String archive;

    static String normalize(String s) {
        return Normalizer.normalize(s,Normalizer.Form.NFKC).trim();
    }

    private static String number(Matcher m) {
        return "第"+Integer.parseInt(m.group(1)!=null ? m.group(1) : m.group(2))+"讲";
    }

    CourseFilter(String title, String group, String teacher) {
        this(title, group, teacher, 0L);
    }

    CourseFilter(String title, String group, String teacher, long dateMillis) {
        String normalizedTitle = normalize(title);
        String name = normalizedTitle;
        String official = normalize(group.split("、",2)[0]);
        Matcher term = TERM.matcher(name);
        boolean prefix = term.find();
        if (prefix) name = name.substring(term.end()).trim();
        String season = prefix ? term.group(1)+term.group(2) : "未标学期";
        if (!prefix && term.reset(official).find()) season = term.group(1)+term.group(2);
        Matcher lesson = NUMBER.matcher(name);
        String index = "未标课次";
        if (lesson.find()) {
            index = number(lesson);
            name = name.substring(0,lesson.start()).trim();
        }
        if ((!prefix || name.isEmpty()) && !official.isEmpty()) name = official;
        name = TERM.matcher(name).replaceFirst("");
        name = TRAILING_PARENS.matcher(name).replaceFirst("");
        name = GREEK_SUFFIX.matcher(name).replaceFirst("").trim();
        String original = name;
        name = OFFICIAL_YEAR.matcher(name).replaceFirst("");
        String className = name.isEmpty() ? "未标班级" : name;
        labels = new String[]{season, className, index};
        archive = (season.equals("未标学期") ? (original.isEmpty() ? className : original) : season + className) + "板书";
        search = normalize(title + " " + group + " " + teacher + " " + season + name + " " + name).toLowerCase(Locale.ROOT);

        // 预计算列表展示文案与占位图样式，避免 ListView 滚动时在主线程重复编译正则与格式化时间
        boolean numbered = index.startsWith("第")
            && TITLE_YEAR_PREFIX.matcher(normalizedTitle).replaceFirst("").startsWith(season + className);
        heading = numbered ? season + className + " · " + index : title;
        String groups = GROUP_YEAR_PREFIX.matcher(group).replaceAll("$1");
        if (!groups.isEmpty()) {
            groups = Pattern.compile("(^|、)" + Pattern.quote(className) + "(?=[αβ]\\d*(?:、|$))")
                .matcher(groups).replaceAll("$1");
        }
        details = teacher.isEmpty() ? groups : teacher + (groups.isEmpty() ? "" : "  ·  " + groups);
        dateText = dateMillis > 0
            ? ROW_DATE.format(Instant.ofEpochMilli(dateMillis).atZone(ZoneId.systemDefault()))
            : "时间未知";
        design = Math.floorMod(Integer.rotateLeft(className.hashCode(), 13), 3);
    }

    String archiveName() {
        return archive;
    }

    boolean matches(String[] selected, int depth, String[] words) {
        for (int i=0;i<depth;i++)
            if (!selected[i].isEmpty() && !selected[i].equals(labels[i])) return false;
        for (String word : words) {
            if (word.isEmpty()) continue;
            Matcher n = NUMBER.matcher(word);
            if (n.find()) {
                if (!number(n).equals(labels[2])) return false;
                word = word.substring(0,n.start());
            }
            if (!search.contains(word)) return false;
        }
        return true;
    }
}
