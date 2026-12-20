package dev.dimo.paperwebconsole.analytics;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** Read only a direct scalar from Plan's own config dialect. Its unquoted % placeholders are not Bukkit YAML. */
final class PlanSetting {
    private PlanSetting() {}
    static String scalar(Path file,String root,String key) throws IOException {
        var parent=Pattern.compile(Pattern.quote(root)+"\\s*:\\s*(?:#.*)?$");
        var value=Pattern.compile(Pattern.quote(key)+"\\s*:\\s*(['\"]?)([a-zA-Z0-9_-]+)\\1(?:\\s+#.*|\\s*)$");
        try(var reader=Files.newBufferedReader(file,StandardCharsets.UTF_8)){
            boolean inside=false; int childIndent=-1;String line;
            while((line=reader.readLine())!=null){
                if(line.startsWith("\uFEFF"))line=line.substring(1);
                String content=line.stripLeading();
                if(content.isBlank()||content.startsWith("#"))continue;
                int indent=line.length()-content.length();
                if(indent==0){
                    if(inside)break;
                    inside=parent.matcher(content).matches();continue;
                }
                if(!inside)continue;
                if(childIndent<0)childIndent=indent;
                if(indent!=childIndent)continue;
                var match=value.matcher(content);
                if(match.matches())return match.group(2);
            }
        }
        return null;
    }
}
