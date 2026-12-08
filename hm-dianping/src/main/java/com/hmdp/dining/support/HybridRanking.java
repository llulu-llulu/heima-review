package com.hmdp.dining.support;

import java.util.*;
import java.util.function.Function;
import java.util.regex.*;
import java.util.stream.Collectors;

public class HybridRanking {
    private static final Pattern WORD=Pattern.compile("[\\p{IsHan}]+|[\\p{L}\\p{N}]+");

    static List<String> tokens(String text) {
        List<String> out=new ArrayList<>();
        Matcher words=WORD.matcher(text.toLowerCase(Locale.ROOT));
        while(words.find()) {
            String word=words.group();
            if(Character.UnicodeScript.of(word.codePointAt(0))!=Character.UnicodeScript.HAN) {
                out.add(word);
                continue;
            }
            int[] chars=word.codePoints().toArray();
            for(int i=0;i<chars.length;i++) {
                out.add(new String(chars,i,1));
                if(i+1<chars.length) out.add(new String(chars,i,2));
            }
        }
        return out;
    }

    public static List<String> bm25(String query,Map<String,String> docs) {
        Map<String,List<String>> terms=new HashMap<>();
        docs.forEach((id,text)->terms.put(id,tokens(text)));
        double avg=terms.values().stream().mapToInt(List::size).average().orElse(1);
        Map<String,Double> scores=new HashMap<>();
        for(String term:new HashSet<>(tokens(query))) {
            long df=terms.values().stream().filter(row->row.contains(term)).count();
            double idf=Math.log(1+(docs.size()-df+0.5)/(df+0.5));
            terms.forEach((id,row)->{
                int tf=Collections.frequency(row,term);
                if(tf>0) scores.merge(id,idf*tf*2.2/(tf+1.2*(0.25+0.75*row.size()/avg)),Double::sum);
            });
        }
        return top(scores);
    }

    public static List<String> fuse(List<String> lexical,List<String> dense) {
        Map<String,Double> scores=new HashMap<>();
        for(List<String> ranking:List.of(lexical,dense))
            for(int i=0;i<ranking.size();i++) scores.merge(ranking.get(i),1.0/(61+i),Double::sum);
        return top(scores);
    }

    private static List<String> top(Map<String,Double> scores) {
        return scores.keySet().stream().sorted(Comparator.<String>comparingDouble(scores::get).reversed().thenComparing(Function.identity()))
                .limit(20).collect(Collectors.toList());
    }
}
