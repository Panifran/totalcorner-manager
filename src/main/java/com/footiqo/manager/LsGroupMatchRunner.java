package com.footiqo.manager;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/**
 * A6 agrupado por liga Footiqo: previsualiza TODAS las ligas TC asociadas y
 * aplica solo enlaces inequivocos entre competiciones, dentro de una transaccion.
 * Conserva A6.1/A6.2 individuales y nunca altera enlaces VERIFIED existentes.
 */
public final class LsGroupMatchRunner {
    private LsGroupMatchRunner() {}
    private static final String[] HEADER={"ls_league_id","tc_league_id","ls_match_id","tc_match_pk","diferencia_segundos","estado"};
    private static final class Candidate {
        final long ls,tc;final String league;final long seconds;
        String status;
        Candidate(long ls,long tc,String league,long seconds){this.ls=ls;this.tc=tc;this.league=league;this.seconds=seconds;}
        String key(){return league+"|"+ls+"|"+tc;}
        String[] csv(String lsLeague){return new String[]{lsLeague,league,Long.toString(ls),Long.toString(tc),Long.toString(seconds),status};}
    }
    private static String arg(String[] args,String name){for(String a:args)if(a.startsWith(name))return a.substring(name.length());throw new IllegalArgumentException("Falta "+name);}
    private static String env(String key,String fallback){String x=System.getenv(key);return x==null||x.trim().isEmpty()?fallback:x;}
    private static long id(String text){if(!text.matches("[1-9][0-9]{0,12}"))throw new IllegalArgumentException("ID incorrecto: "+text);return Long.parseLong(text);}
    private static String clean(String s){return s==null?"":s.replace('\n',' ').replace('\r',' ').replace('\t',' ');}
    private static void write(Writer w,String... cols)throws IOException{
        for(int i=0;i<cols.length;i++){
            if(i>0)w.write(',');w.write('"');w.write(cols[i].replace("\"","\"\""));w.write('"');
        }w.write("\r\n");
    }
    private static List<String> leagueIds(String text,long ls)throws IOException{
        Set<String> result=new LinkedHashSet<String>();
        for(String s:text.split(",")){String tc=Long.toString(id(s.trim()));
            LeagueMappingRegistry.Association a=LeagueMappingRegistry.load().get(tc);
            if(a==null||!a.lsId.equals(Long.toString(ls)))throw new IOException("TC "+tc+" no corresponde a LS "+ls+" en registro");
            if(!result.add(tc))throw new IOException("TC duplicada "+tc);
        }
        if(result.isEmpty())throw new IOException("No hay ligas TC asociadas a LS="+ls);
        List<String> sorted=new ArrayList<String>(result);Collections.sort(sorted,(a,b)->Long.compare(Long.parseLong(a),Long.parseLong(b)));
        return sorted;
    }
    private static SortedMap<String,Candidate> build(long ls,List<String> tcs,String from,String to,int tolerance)throws Exception{
        SortedMap<String,Candidate> all=new TreeMap<String,Candidate>();
        for(String tc:tcs){
            Path fresh=Files.createTempFile("a61-grupo-ls"+ls+"-tc"+tc+"-",".csv");
            Files.deleteIfExists(fresh);
            try {
                A61MatchPreviewRunner.run(new String[]{"--ls-league-id="+ls,"--tc-league-id="+tc,
                    "--from="+from,"--to-exclusive="+to,"--tolerance-minutes="+tolerance,"--output="+fresh});
                A62MatchLinksRunner.CsvResult rows=A62MatchLinksRunner.load(fresh);
                System.out.println("LS_GROUP_TC\t"+tc+"\t"+rows.ready.size()+"\t"+rows.otherRows);
                for(A62MatchLinksRunner.Pair pair:rows.ready.values()){
                    Candidate c=new Candidate(pair.ls,pair.tc,tc,pair.seconds);
                    if(all.put(c.key(),c)!=null)throw new IOException("Candidato duplicado: "+c.key());
                }
            }finally{Files.deleteIfExists(fresh);}
        }
        classifySolapamientos(all);
        return all;
    }
    private static void classifySolapamientos(SortedMap<String,Candidate> all){
        Map<Long,Integer> lsCounts=new HashMap<Long,Integer>(),tcCounts=new HashMap<Long,Integer>();
        for(Candidate c:all.values()){
            lsCounts.put(c.ls,lsCounts.getOrDefault(c.ls,0)+1);
            tcCounts.put(c.tc,tcCounts.getOrDefault(c.tc,0)+1);
        }
        for(Candidate c:all.values()){
            c.status=lsCounts.get(c.ls)>1||tcCounts.get(c.tc)>1
                ?"REVISAR_SOLAPAMIENTO_TC":"LISTO_PARA_INSERTAR";
        }
    }
    private static void writePlan(Path path,long ls,SortedMap<String,Candidate> matches)throws IOException{
        if(Files.exists(path))throw new IOException("Archivo existente; no sobrescribir: "+path);
        if(path.getParent()!=null)Files.createDirectories(path.getParent());
        try(Writer w=new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(path,StandardOpenOption.CREATE_NEW),StandardCharsets.UTF_8))){
            w.write('\uFEFF');write(w,HEADER);
            for(Candidate c:matches.values())write(w,c.csv(Long.toString(ls)));
        }
    }
    private static SortedMap<String,Candidate> readPlan(Path path,long ls)throws Exception{
        List<List<String>> rows=A62MatchLinksRunner.parseCsv(path);
        if(rows.isEmpty()||!Arrays.asList(HEADER).equals(rows.get(0)))throw new IOException("Formato de informe de grupo incorrecto");
        SortedMap<String,Candidate> all=new TreeMap<String,Candidate>();
        for(int i=1;i<rows.size();i++){
            List<String> p=rows.get(i);if(p.size()!=6||id(p.get(0))!=ls)throw new IOException("Informe de otra LS o fila invalida " +(i+1));
            Candidate c=new Candidate(id(p.get(2)),id(p.get(3)),Long.toString(id(p.get(1))),Long.parseLong(p.get(4)));
            c.status=p.get(5);
            if(!"LISTO_PARA_INSERTAR".equals(c.status)&&!"REVISAR_SOLAPAMIENTO_TC".equals(c.status))throw new IOException("Estado inesperado");
            if(all.put(c.key(),c)!=null)throw new IOException("Pareja repetida en informe");
        }return all;
    }
    private static boolean same(SortedMap<String,Candidate> a,SortedMap<String,Candidate> b){
        if(!a.keySet().equals(b.keySet()))return false;
        for(String k:a.keySet()){
            Candidate x=a.get(k),y=b.get(k);
            if(x.seconds!=y.seconds||!x.status.equals(y.status))return false;
        }return true;
    }
    private static int[] counts(SortedMap<String,Candidate> all){int safe=0,amb=0;for(Candidate c:all.values())if("LISTO_PARA_INSERTAR".equals(c.status))safe++;else amb++;return new int[]{safe,amb};}
    private static void selfTest()throws Exception{
        Candidate a=new Candidate(10,20,"37",0),b=new Candidate(10,21,"1100",60),c=new Candidate(11,22,"18487",0);
        SortedMap<String,Candidate> map=new TreeMap<String,Candidate>();
        for(Candidate p:Arrays.asList(a,b,c))map.put(p.key(),p);
        classifySolapamientos(map);
        if(!"REVISAR_SOLAPAMIENTO_TC".equals(a.status)||!"REVISAR_SOLAPAMIENTO_TC".equals(b.status)
            ||!"LISTO_PARA_INSERTAR".equals(c.status))throw new AssertionError("Clasificacion de solapamientos invalida");
        Path tmp=Files.createTempFile("ls-group-selftest-",".csv");Files.deleteIfExists(tmp);
        try{writePlan(tmp,15,map);if(!same(map,readPlan(tmp,15)))throw new AssertionError("Plan agrupado no reproducible");}
        finally{Files.deleteIfExists(tmp);}
        if(counts(map)[0]!=1||counts(map)[1]!=2)throw new AssertionError("Solapamientos no detectados");
        System.out.println("LS_GROUP_SELF_TEST_OK: no une candidatos ambiguos de 2 ligas TC");
    }
    /** Informe A5.1 conjunto LS; no crea ni modifica mappings de equipos. */
    private static void auditTeams(long ls,List<String> tcs,Path output)throws Exception{
        if(Files.exists(output))throw new IOException("Archivo existente; no sobrescribir: "+output);
        if(output.getParent()!=null)Files.createDirectories(output.getParent());
        String url=env("TOTALCORNER_DB_URL","jdbc:mysql://localhost:3307/freefootstats?serverTimezone=UTC&useUnicode=true");
        DriverManager.setLoginTimeout(15);Class.forName("com.mysql.cj.jdbc.Driver");
        try(Connection db=DriverManager.getConnection(url,env("TOTALCORNER_DB_USER","root"),env("TOTALCORNER_DB_PASSWORD",""))){
            db.setReadOnly(true);
            try(Writer w=new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(output,StandardOpenOption.CREATE_NEW),StandardCharsets.UTF_8));
                PreparedStatement p=db.prepareStatement(A51ExistingTeamsRunner.SQL)){
                w.write('\uFEFF');write(w,"ls_league_id","tc_league_id","tc_team_pk","tc_api_id","tc_name","estado","equipos_footiqo");
                p.setQueryTimeout(240);
                for(String tc:tcs){
                    p.setString(1,tc);p.setString(2,tc);p.setLong(3,ls);p.setLong(4,ls);
                    int total=0,verified=0,missing=0,conflicts=0;
                    try(ResultSet r=p.executeQuery()){
                        while(r.next()){
                            String teams=r.getString("teams_footiqo");
                            String status=r.getString("estado");
                            if(teams!=null&&teams.contains(" | ")){status="REVISAR_MAPPING_MULTIPLE";conflicts++;}
                            else if("VERIFIED".equals(status))verified++;else missing++;
                            total++;
                            write(w,Long.toString(ls),tc,Long.toString(r.getLong("tc_team_pk")),
                                r.getString("tc_team_id_api"),r.getString("tc_team_name"),status,teams==null?"":teams);
                        }
                    }
                    System.out.println("LS_GROUP_TEAM_RESULT\t"+tc+"\t"+total+"\t"+verified+"\t"+missing+"\t"+conflicts);
                }
            }
        }catch(Exception e){Files.deleteIfExists(output);throw e;}
        System.out.println("LS_GROUP_TEAMS_CSV\t"+output);
        System.out.println("LS_GROUP_DONE | A5.1 de todas las TC. Solo lectura; los sin VERIFY se resuelven desde A5.2/A5.3 de esa TC.");
    }

    static void run(String[] args)throws Exception{
        if(args.length==1&&"--self-test".equals(args[0])){selfTest();return;}
        String mode=arg(args,"--mode=");if(!"PREVIEW".equals(mode)&&!"APPLY".equals(mode)&&!"TEAMS".equals(mode))throw new IOException("Modo invalido");
        long ls=id(arg(args,"--ls-league-id="));
        List<String> tcs=leagueIds(arg(args,"--tc-league-ids="),ls);
        String from=LocalDate.parse(arg(args,"--from=")).toString(),to=LocalDate.parse(arg(args,"--to-exclusive=")).toString();
        if(!LocalDate.parse(to).isAfter(LocalDate.parse(from)))throw new IOException("Rango fechas incorrecto");
        int tolerance=Integer.parseInt(arg(args,"--tolerance-minutes="));
        if(tolerance<0||tolerance>15)throw new IOException("Enlace automatico solo hasta 15 min; usar A6.3 para revisar mas margen");
        if(env("TOTALCORNER_DB_PASSWORD","").isEmpty())throw new IOException("Falta TOTALCORNER_DB_PASSWORD");
        Path file=Paths.get(arg(args,"--plan=")).toAbsolutePath().normalize();
        System.out.println("=== GRUPO LS "+ls+" | TC="+tcs+" | "+mode+" | API=0 ===");
        if("TEAMS".equals(mode)){auditTeams(ls,tcs,file);return;}
        SortedMap<String,Candidate> fresh=build(ls,tcs,from,to,tolerance);
        int[] totals=counts(fresh);
        System.out.println("LS_GROUP_RESULT\t"+ls+"\t"+tcs.size()+"\t"+totals[0]+"\t"+totals[1]);
        if("PREVIEW".equals(mode)){
            writePlan(file,ls,fresh);System.out.println("LS_GROUP_PLAN\t"+file);
            System.out.println("LS_GROUP_DONE | Solo lectura. Los solapamientos entre TC NO son aplicables.");return;
        }
        SortedMap<String,Candidate> approved=readPlan(file,ls);
        if(!same(approved,fresh))throw new IOException("Informe de grupo desactualizado. Repetir previsualizacion antes de aplicar.");
        if(totals[0]==0){System.out.println("LS_GROUP_DONE | 0 enlaces seguros; no hay escrituras");return;}
        String url=env("TOTALCORNER_DB_URL","jdbc:mysql://localhost:3307/freefootstats?serverTimezone=UTC&useUnicode=true");
        DriverManager.setLoginTimeout(15);Class.forName("com.mysql.cj.jdbc.Driver");
        int applied=0;
        try(Connection db=DriverManager.getConnection(url,env("TOTALCORNER_DB_USER","root"),env("TOTALCORNER_DB_PASSWORD",""))){
            A62MatchLinksRunner.ensureTransactionalSchema(db);
            db.setAutoCommit(false);boolean committed=false;
            try(PreparedStatement insert=db.prepareStatement(A62MatchLinksRunner.APPLY_SQL)){
                insert.setQueryTimeout(120);
                for(Candidate c:fresh.values()){
                    if(!"LISTO_PARA_INSERTAR".equals(c.status))continue;
                    insert.setLong(1,c.ls);insert.setLong(2,c.tc);insert.setString(3,c.league);insert.setLong(4,ls);
                    insert.setString(5,from);insert.setString(6,to);insert.setString(7,from);insert.setString(8,to);
                    insert.setLong(9,tolerance*60L);
                    if(insert.executeUpdate()!=1)throw new SQLException("Enlace ya no seguro para LS partido "+c.ls+" TC partido "+c.tc+"; ROLLBACK");
                    applied++;
                }
                db.commit();committed=true;
            }finally{if(!committed)db.rollback();db.setAutoCommit(true);}
        }
        System.out.println("LS_GROUP_APPLIED\t"+applied);
        String auditArg=arg(args,"--audit=");
        if(!"-".equals(auditArg)){
            Path audit=Paths.get(auditArg).toAbsolutePath().normalize();
            try{
                if(audit.getParent()!=null)Files.createDirectories(audit.getParent());
                try(Writer w=new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(audit,StandardOpenOption.CREATE_NEW),StandardCharsets.UTF_8))){
                    w.write('\uFEFF');write(w,HEADER);
                    for(Candidate c:fresh.values())if("LISTO_PARA_INSERTAR".equals(c.status))write(w,c.csv(Long.toString(ls)));
                }System.out.println("LS_GROUP_AUDIT\t"+audit);
            }catch(IOException ex){System.out.println("LS_GROUP_AUDIT_WARNING: COMMIT realizado pero no se genero informe: "+clean(ex.getMessage()));}
        }
        System.out.println("LS_GROUP_DONE | COMMIT confirmado; nunca se han modificado enlaces existentes.");
    }
    public static void main(String[] args){try{run(args);}catch(Throwable ex){System.err.println("LS_GROUP_ERROR: "+clean(ex.getMessage()));System.exit(2);}}
}
