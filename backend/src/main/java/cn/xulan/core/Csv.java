package cn.xulan.core;

import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;

/** Shared CSV encoding for reports and import errors. User text must not become a spreadsheet formula. */
public final class Csv {
    private Csv() {}
    private static String cell(Object value) {
        String text=Objects.toString(value,"").replace("\r"," ").replace("\n"," ").replace("\t"," ");
        if(!text.isBlank() && "=+-@＝＋－＠".indexOf(text.stripLeading().charAt(0))>=0)text="'"+text;
        return "\""+text.replace("\"","\"\"")+"\"";
    }
    public static String line(Object... values) {
        return Arrays.stream(values).map(Csv::cell).collect(Collectors.joining(","))+"\r\n";
    }
}
