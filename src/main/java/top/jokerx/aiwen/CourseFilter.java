package top.jokerx.aiwen;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CourseFilter {
    private static final Pattern TERM = Pattern.compile("^(?:20)?(\\d{2})\\s*([寒春暑夏秋冬])");
    private static final Pattern NUMBER = Pattern.compile("(?:[-—–−]\\s*(\\d{1,3})|第?\\s*(\\d{1,3})\\s*[讲节次])$");
    final String[] labels;
    final String search;
    private final String archive;

    static String normalize(String s) {
        return Normalizer.normalize(s,Normalizer.Form.NFKC).trim();
    }

    private static String number(Matcher m) {
        return "第"+Integer.parseInt(m.group(1)!=null ? m.group(1) : m.group(2))+"讲";
    }

    CourseFilter(String title, String group, String teacher) {
        String name = normalize(title);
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
        name = TERM.matcher(name).replaceFirst("").replaceFirst("\\s*\\([^()]*\\)$","")
            .replaceFirst("[αβ]\\d*$","").trim();
        String original=name;
        name=name.replaceFirst("^20\\d{4}(?=\\d)","");
        labels = new String[]{season,name.isEmpty() ? "未标班级" : name,index};
        archive=(season.equals("未标学期") ? (original.isEmpty() ? labels[1] : original) : season+labels[1])+"板书";
        search = normalize(title+" "+group+" "+teacher+" "+season+name+" "+name).toLowerCase(Locale.ROOT);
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
