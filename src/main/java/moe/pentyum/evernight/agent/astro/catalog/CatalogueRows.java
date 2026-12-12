package moe.pentyum.evernight.agent.astro.catalog;

import java.util.*;
import java.io.*;

/** The reference catalogue uses header-keyed TSV rows. */
public final class CatalogueRows {
    private CatalogueRows(){}
    public static List<Map<String,String>> tsv(Reader input)throws IOException{
        try(var r=new BufferedReader(input)){
            String[] header=r.readLine().strip().split("\t");List<Map<String,String>> out=new ArrayList<>();
            for(String line;(line=r.readLine())!=null;){
                if(line.isBlank()||line.startsWith("#"))continue;
                String[] vals=line.split("\t",-1);Map<String,String> row=new HashMap<>();
                for(int j=0;j<header.length;j++) row.put(header[j],j<vals.length?vals[j]:"");out.add(row);
            }return out;
        }
    }
    public static double num(Map<String,String> m,String k,double fallback){
        String v=m.get(k);if(v==null||v.isBlank())return fallback;
        try{double d=Double.parseDouble(v);return Double.isFinite(d)?d:fallback;}catch(NumberFormatException ex){return fallback;}
    }
}
