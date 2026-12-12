package com.footiqo.manager;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bloque 2 operativo: una ejecucion por liga y un unico informe. Java 8. */
public final class Block2SimplePanel extends JPanel {
    private static final long serialVersionUID=1L;
    private static final ZoneId MADRID=ZoneId.of("Europe/Madrid");
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final Pattern NUMBER=Pattern.compile("(\\d+)");
    private final Supplier<String> downloader,java8,baseConfig;
    private final Supplier<Properties> publication;
    private final Supplier<Boolean> managerBusy;
    private final Consumer<Boolean> setManagerBusy;
    private final JComboBox<String> operation=new JComboBox<String>(new String[]{
        "Actualizar partidos y cuotas recientes", "Completar historico de ligas", "Regenerar ZIP y Coverage (revision local)"});
    private final JComboBox<Choice> scope=new JComboBox<Choice>();
    private final JCheckBox repeatToday=new JCheckBox("Volver a consultar calendarios aunque ya se hayan revisado hoy",false);
    private final JButton start=new JButton("Ejecutar / Reanudar"),stop=new JButton("Detener"),openLog=new JButton("Abrir carpeta del informe");
    private final JLabel state=new JLabel("Selecciona una operacion. Las comprobaciones se realizan automaticamente.");
    private final JTextArea console=new JTextArea(16,100);
    private final DefaultTableModel model=new DefaultTableModel(new Object[]{
        "Liga TC", "Nombre", "Calendario", "Temporada TC/LS", "Enlaces nuevos", "JSON HTTP", "B3 JSON validos", "Cuotas B4", "Pend. B4", "Estado"},0){
        private static final long serialVersionUID=1L;
        @Override public boolean isCellEditable(int row,int col){return false;}
    };
    private final JTable table=new JTable(model);
    private volatile Process child;
    private volatile boolean running,cancelled;
    private Path lastFolder;

    static final class Choice {
        final String id,name,ls;
        Choice(String id,String name,String ls){this.id=id;this.name=name;this.ls=ls;}
        @Override public String toString(){return id==null?name:("TC " +id+" · "+name+" (LS "+ls+")");}
    }
    static final class Result {
        final Choice league;
        String calendar="—",season="—",links="0",json="0",b3="—",coverage="0",b4Pending="—",status="OK",detail="";
        Result(Choice l){league=l;}
        String[] row(){return new String[]{league.id,league.name,calendar,season,links,json,b3,coverage,b4Pending,status};}
    }
    static final class Run {
        final List<String> output=new ArrayList<String>();
        int exit;
        boolean failed;
        String reason="";
        boolean has(String marker){for(String s:output)if(s.contains(marker))return true;return false;}
        String line(String start){for(int i=output.size()-1;i>=0;i--)if(output.get(i).startsWith(start))return output.get(i);return "";}
    }

    public Block2SimplePanel(Supplier<String> downloader,Supplier<String> java8,Supplier<String> baseConfig,
                             Supplier<Properties> publication,Supplier<Boolean> managerBusy,Consumer<Boolean> setManagerBusy) {
        super(new BorderLayout(6,6));
        this.downloader=downloader;this.java8=java8;this.baseConfig=baseConfig;this.publication=publication;
        this.managerBusy=managerBusy;this.setManagerBusy=setManagerBusy;
        setBorder(new EmptyBorder(8,6,6,6));
        JPanel top=new JPanel();top.setLayout(new BoxLayout(top,BoxLayout.Y_AXIS));
        JLabel heading=new JLabel("Bloque 2 · Actualizacion sencilla");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD,18f));top.add(heading);
        top.add(new JLabel("Un solo boton por tarea: controles internos, enlaces seguros, reanudacion y un informe por liga."));
        JPanel settings=new JPanel(new FlowLayout(FlowLayout.LEFT,8,4));
        settings.add(new JLabel("Operacion:"));settings.add(operation);
        settings.add(new JLabel("Alcance:"));scope.setPreferredSize(new Dimension(295,28));settings.add(scope);
        top.add(settings);
        top.add(repeatToday);
        JPanel actions=new JPanel(new FlowLayout(FlowLayout.LEFT,7,3));
        actions.add(start);actions.add(stop);actions.add(openLog);top.add(actions);
        top.add(state);add(top,BorderLayout.NORTH);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(24);
        int[] widths={70,205,100,200,100,100,115,100,90,190};
        for(int i=0;i<widths.length;i++)table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        console.setEditable(false);console.setFont(new Font(Font.MONOSPACED,Font.PLAIN,12));
        JSplitPane split=new JSplitPane(JSplitPane.VERTICAL_SPLIT,new JScrollPane(table),new JScrollPane(console));
        split.setResizeWeight(.40);add(split,BorderLayout.CENTER);
        JLabel note=new JLabel("No publica en la web. Los ambiguos quedan pendientes; los trabajos completados se conservan.");
        add(note,BorderLayout.SOUTH);
        start.addActionListener(e->start());stop.addActionListener(e->cancel());
        openLog.addActionListener(e->{if(lastFolder!=null)try{Desktop.getDesktop().open(lastFolder.toFile());}catch(Exception ex){warn(ex.getMessage());}});
        operation.addActionListener(e->{
            repeatToday.setEnabled(operation.getSelectedIndex()==0);
            scope.setEnabled(operation.getSelectedIndex()!=2);
        });
        stop.setEnabled(false);repeatToday.setEnabled(true);
        updateLeagues();
    }

    /** Lee exclusivamente asociaciones activadas en Bloque 1, no mezcla ligas desactivadas. */
    public void updateLeagues(){
        if(running)return;
        String prior=scope.getSelectedItem() instanceof Choice?((Choice)scope.getSelectedItem()).id:null;
        scope.removeAllItems();scope.addItem(new Choice(null,"Todas las ligas activas",null));
        for(LeagueMappingRegistry.Association a:LeagueMappingRegistry.load().values())
            if(a.updates)scope.addItem(new Choice(a.tcId,a.name,a.lsId));
        if(prior!=null)for(int i=1;i<scope.getItemCount();i++)if(prior.equals(scope.getItemAt(i).id)){scope.setSelectedIndex(i);break;}
    }
    private void warn(String message){JOptionPane.showMessageDialog(this,message,"Bloque 2",JOptionPane.WARNING_MESSAGE);}
    private static int severity(String status){
        if(status.startsWith("ERROR"))return 100;
        if(status.contains("BLOQUEADO")||status.startsWith("REVISAR B3")||status.startsWith("REVISAR B4"))return 80;
        if(status.startsWith("REVISAR CALENDARIO"))return 70;
        if(status.startsWith("PENDIENTE B3/B4")||status.startsWith("PENDIENTE B3"))return 65;
        if(status.startsWith("REINTENTO API")||status.startsWith("B3 ")||status.startsWith("SIN PRESUPUESTO")||status.startsWith("REVISAR PRESUPUESTO"))return 60;
        if(status.startsWith("REVISAR ENLACES")||status.startsWith("REVISAR MAPPING"))return 50;
        if(status.startsWith("REVISAR TEMPORADA"))return 45;
        if(status.startsWith("ALERTA TEMPORADA"))return 40;
        if(status.startsWith("REVISAR CANDIDATOS"))return 30;
        return 0;
    }
    private static void issue(Result r,String status,String detail){
        if(severity(status)>severity(r.status))r.status=status;
        if(detail!=null&&!detail.isEmpty())
            r.detail=(r.detail.isEmpty()?"":r.detail+"; ")+detail;
    }
    private static final class QueueState {
        int matches,done,ready,expired,running,waiting,blocked;
        static QueueState parse(String raw)throws IOException{
            if(raw==null||!raw.startsWith("B3_QUEUE_SUMMARY|"))throw new IOException("Falta resumen de cola B3");
            QueueState q=new QueueState();
            q.matches=numberAfter(raw,"matches=");q.done=numberAfter(raw,"json_ok=");
            q.ready=numberAfter(raw,"ready=");q.expired=numberAfter(raw,"expired=");
            q.running=numberAfter(raw,"running=");q.waiting=numberAfter(raw,"waiting=");
            q.blocked=numberAfter(raw,"blocked=");
            if(q.matches<0||q.done<0||q.ready<0||q.expired<0||q.running<0
                ||q.waiting<0||q.blocked<0||q.done+q.ready+q.running+q.waiting+q.blocked!=2*q.matches)
                throw new IOException("Resumen B3 inconsistente: "+raw);
            return q;
        }
    }
    private void append(String s){console.append(s+"\n");console.setCaretPosition(console.getDocument().getLength());}
    private void cancel(){cancelled=true;Process p=child;if(p!=null)p.destroy();state.setText("Deteniendo: los COMMIT ya realizados permanecen guardados.");}
    private static String env(String s){String value=System.getenv(s);return value==null?"":value.trim();}
    private static String scrub(String s){return s==null?"":s.replace('\r',' ').replace('\n',' ').replace('\t',' ');}
    private static int numberAfter(String line,String key){
        Matcher m=Pattern.compile(Pattern.quote(key)+"(\\d+)").matcher(line);return m.find()?Integer.parseInt(m.group(1)):-1;
    }
    private void start(){
        if(running||managerBusy.get()) {warn("Hay un proceso en marcha.");return;}
        final int mode=operation.getSelectedIndex();
        final Choice selected=(Choice)scope.getSelectedItem();
        final List<Choice> targets=new ArrayList<Choice>();
        if(selected==null){warn("No hay ligas disponibles");return;}
        if(selected.id!=null)targets.add(selected);
        else for(int i=1;i<scope.getItemCount();i++)targets.add(scope.getItemAt(i));
        if(targets.isEmpty()){warn("No hay ligas con actualizaciones activadas en Bloque 1");return;}
        final Path dir,exe,conf,logFolder;
        final String cp;
        try {
            dir=Paths.get(downloader.get().trim()).toAbsolutePath().normalize();
            exe=Paths.get(java8.get().trim()).toAbsolutePath().normalize();
            conf=Paths.get(baseConfig.get().trim()).toAbsolutePath().normalize();
            if(!Files.isRegularFile(dir.resolve("pom.xml")))throw new IOException("Configura la carpeta de totalcorner-downloader.");
            if(!Files.isRegularFile(exe))throw new IOException("No se encuentra el ejecutable Java 8.");
            if(!Files.isRegularFile(conf))throw new IOException("No se encuentra el properties de ligas.");
            if(mode!=2 && (env("TOTALCORNER_DB_PASSWORD").isEmpty()||env("TOTALCORNER_API_TOKEN").isEmpty()))
                throw new IOException("Faltan TOTALCORNER_DB_PASSWORD o TOTALCORNER_API_TOKEN.");
            cp=TotalCornerManager.managerCodeLocation()+File.pathSeparator+TotalCornerManager.buildClasspath(dir);
            logFolder=dir.resolve("target/totalcorner-manager-logs/block2-simple/");Files.createDirectories(logFolder);
        }catch(Exception ex){warn(ex.getMessage());return;}
        boolean force=mode==0&&repeatToday.isSelected();
        String action=mode==0?"Actualizacion diaria":mode==1?"Completar historico":"Regenerar archivos locales";
        if(mode==2) {
            int confirmation=JOptionPane.showConfirmDialog(this,
                "Se generaran ZIP e informes locales segun la configuracion de B5.\n"
                +"Se archivaran versiones anteriores. NO se publica en la web. ¿Continuar?",
                "Confirmar generacion de archivos",JOptionPane.YES_NO_OPTION);
            if(confirmation!=JOptionPane.YES_OPTION)return;
        }
        model.setRowCount(0);console.setText("");append("=== "+action.toUpperCase(Locale.ROOT)+" ===");
        append(mode==2 ? "ZIP comerciales segun B5; ZIP internos de ligas activas (la seleccion TC no aplica)."
                       : ("Ligas: "+targets.size()+". Controles internos, solo enlaces seguros."));
        final Path folder=logFolder;lastFolder=folder;
        running=true;cancelled=false;setManagerBusy.accept(true);start.setEnabled(false);stop.setEnabled(true);
        scope.setEnabled(false);operation.setEnabled(false);repeatToday.setEnabled(false);
        state.setText("Procesando "+targets.size()+" ligas. Puedes detener y reanudar sin borrar datos.");
        new SwingWorker<String,String>(){
            @Override protected String doInBackground(){
                int successes=0,review=0,errors=0;String stamp=LocalDateTime.now(MADRID).format(STAMP);
                Path logfile=folder.resolve("block2-"+(mode==0?"diario":mode==1?"historico":"archivos")+"-"+stamp+".log");
                Path csv=folder.resolve("block2-estado-"+stamp+".csv");
                try(BufferedWriter out=Files.newBufferedWriter(logfile,StandardCharsets.UTF_8);
                    BufferedWriter report=Files.newBufferedWriter(csv,StandardCharsets.UTF_8)) {
                    report.write("tc_id,nombre,calendario,temporada_tc_vs_ls,enlaces_nuevos,peticiones_json,b3_json_validos,cuotas_b4,b4_pendientes,estado,detalle\r\n");
                    if(mode==2){
                        // ZIP: accion sobre datasets desde B5; JAMAS sube a la web ni aprueba Coverage comercial.
                        files(publication.get(),dir,exe,cp,out,this::publish);
                        report.write("-,ZIP/coverage,-,-,-,-,-,-,-,REVISION,Comprobar Coverage de revision antes de publicarlo\r\n");
                        review++;
                    }else{
                        Map<String,String[]> season=mode==0 ? seasons(targets,dir,exe,cp,out,this::publish)
                                                               : Collections.<String,String[]>emptyMap();
                        int budget=mode==0?400:1600;
                        for(int idx=0;idx<targets.size();idx++){
                            Choice l=targets.get(idx);if(cancelled)break;
                            Result r=new Result(l);
                             String[] seasonData=season.get(l.ls+"|"+l.id);
                             if(mode==0 && seasonData==null){
                                r.season="No comprobada";
                                 issue(r,"REVISAR TEMPORADA","Falta SEASON_TC_RESULT para TC "+l.id);
                             } else if(seasonData!=null){
                                r.season="TC "+seasonData[0]+" / LS "+seasonData[1];
                                if("ALERTA".equals(seasonData[2])){
                                     issue(r,"ALERTA TEMPORADA","TC "+l.id+": "+seasonData[3]);
                                 } else if("NO_COMPROBADO".equals(seasonData[2])){
                                     r.season="No comprobada";
                                     issue(r,"REVISAR TEMPORADA","TC "+l.id+": "+seasonData[3]);
                                 }
                            }
                            publish("\n===== " +l+" ["+(idx+1)+"/"+targets.size()+"] =====");
                            try {
                                Path sel=selectConfig(conf,dir,l.id);
                                // Un problema de calendario o de matching NO debe impedir descargar
                                // JSON ya pendientes de partidos VERIFIED ni actualizar B4.
                                boolean calendarOk=true;
                                if(mode==0) {
                                    try {calendar(l,dir,exe,cp,sel,force,out,this::publish,r);}
                                    catch(Exception ex){
                                        calendarOk=false;
                                        issue(r,"REVISAR CALENDARIO",scrub(ex.getMessage()));
                                        publish("AVISO calendario TC "+l.id+": "+scrub(ex.getMessage()));
                                    }
                                }
                                if(calendarOk) {
                                    try {links(l,dir,exe,cp,folder,mode==0,out,this::publish,r);}
                                    catch(Exception ex){
                                        issue(r,"REVISAR ENLACES",scrub(ex.getMessage()));
                                        publish("AVISO enlaces TC "+l.id+": "+scrub(ex.getMessage())
                                            +". Se continua con B3/B4 de enlaces VERIFIED existentes.");
                                    }
                                }else publish("AVISO: no se crean enlaces nuevos sin calendario confirmado. B3/B4 continuan.");
                                int max=Math.min(budget,mode==0?40:200);
                                try {
                                    int spent=odds(l,dir,exe,cp,mode==0,max,out,this::publish,r);
                                    budget-=spent;
                                    if(max>0 && spent>=max && "OK".equals(r.status))
                                        issue(r,"REVISAR PRESUPUESTO","Presupuesto B3 por liga agotado");
                                }catch(Exception ex){
                                    issue(r,"REVISAR B3",scrub(ex.getMessage()));
                                    publish("AVISO B3 TC "+l.id+": "+scrub(ex.getMessage())
                                        +". Se continua con B4 para JSON ya disponibles.");
                                }
                                try { coverage(l,dir,exe,cp,sel,mode==0,out,this::publish,r); }
                                catch(Exception ex){
                                    issue(r,"REVISAR B4",scrub(ex.getMessage()));
                                    publish("AVISO B4 TC "+l.id+": "+scrub(ex.getMessage()));
                                }
                                if(budget<=0)publish("AVISO: presupuesto HTTP B3 agotado; las ligas siguientes se auditaran sin descargar JSON.");
                            }catch(Exception ex){
                                issue(r,"ERROR / REVISAR",scrub(ex.getMessage()));
                                publish("ERROR en "+l.id+": "+scrub(ex.getMessage()));
                            }
                            if(r.status.startsWith("ERROR"))errors++;
                            else if(!"OK".equals(r.status))review++;
                            else successes++;
                            final Result shown=r;
                            SwingUtilities.invokeLater(()->model.addRow(shown.row()));
                            csvRow(report,r);
                            out.flush();report.flush();
                        }
                    }
                    publish("\nINFORME CSV: "+csv.toAbsolutePath());
                    publish("LOG COMPLETO: "+logfile.toAbsolutePath());
                    return "Finalizado: "+successes+" OK, "+review+" revisar, "+errors+" errores"+(cancelled?" (interrumpido)":"");
                }catch(Exception ex){return "ERROR GENERAL: "+scrub(ex.getMessage());}
            }
            @Override protected void process(List<String> chunks){for(String line:chunks)append(line);}
            @Override protected void done(){
                String result;try{result=get();}catch(Exception ex){result="ERROR: "+scrub(ex.getMessage());}
                state.setText(result);append("\n"+result);
                running=false;child=null;setManagerBusy.accept(false);
                start.setEnabled(true);stop.setEnabled(false);scope.setEnabled(operation.getSelectedIndex()!=2);operation.setEnabled(true);
                repeatToday.setEnabled(operation.getSelectedIndex()==0);
            }
            /** Temporadas: comprobacion individual de cada TC activo, con cache diaria por LS+TC. */
            private Map<String,String[]> seasons(List<Choice> targets,Path dir,Path exe,String cp,
                                                  BufferedWriter out,Consumer<String> events)throws Exception{
                LinkedHashMap<String,LinkedHashSet<String>> lsToTc=new LinkedHashMap<String,LinkedHashSet<String>>();
                // Solo los TC que efectivamente se van a actualizar en esta ejecucion.
                for(Choice c:targets){
                    lsToTc.putIfAbsent(c.ls,new LinkedHashSet<String>());
                    lsToTc.get(c.ls).add(c.id);
                }
                StringJoiner params=new StringJoiner(",");
                for(Map.Entry<String,LinkedHashSet<String>> e:lsToTc.entrySet()){
                    if(e.getValue().isEmpty())continue;
                    StringJoiner tc=new StringJoiner(";");for(String id:e.getValue())tc.add(id);
                    params.add(e.getKey()+":"+tc.toString());
                }
                Map<String,String[]> result=new HashMap<String,String[]>();
                if(params.length()==0)return result;
                try{
                    Run call=process(dir,exe,cp,"com.footiqo.totalcorner.SeasonChangeAlertRunner",
                            opts("--pairs="+params.toString()),out,events,true);
                    for(String line:call.output){
                        if(!line.startsWith("SEASON_TC_RESULT|"))continue;
                        String[] f=line.split("\\|",-1);
                        if(f.length>=7)result.put(f[1]+"|"+f[2],new String[]{f[3],f[4],f[5],f[6]});
                    }
                    if(call.failed || !call.has("SEASON_CHECK_FINISHED"))
                        events.accept("AVISO: no se pudo terminar la comprobacion de temporadas.");
                }catch(Exception ex){events.accept("AVISO: temporadas no comprobadas: "+scrub(ex.getMessage()));}
                return result;
            }
            private void log(BufferedWriter out,String s,Consumer<String> events)throws IOException{
                out.write(s);out.newLine();events.accept(s);
            }
            private Run process(Path dir,Path exe,String cp,String cls,List<String> args,
                                BufferedWriter out,Consumer<String> events,boolean api)throws Exception{
                if(cancelled)throw new InterruptedException("Interrumpido");
                List<String> command=new ArrayList<String>(Arrays.asList(exe.toString(),"-Dfile.encoding=UTF-8","-cp",cp,cls));
                command.addAll(args);
                ProcessBuilder pb=new ProcessBuilder(command);pb.directory(dir.toFile());pb.redirectErrorStream(true);
                if(!api)pb.environment().remove("TOTALCORNER_API_TOKEN");
                Process p=pb.start();child=p;Run result=new Run();
                try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8))){
                    String line;
                    while((line=r.readLine())!=null){
                        out.write(line);out.newLine();
                        if(result.output.size()<10000)result.output.add(line);
                        if(line.startsWith("SEASON_TC_RESULT|")||line.startsWith("SEASON_RESULT|")||line.startsWith("SEASON_CANDIDATE_ERROR|")||line.startsWith("B12_EQUIVALENCIA_TC")||line.startsWith("B12_EQUIVALENCIAS_CSV")||line.startsWith("B12_REVISAR_PARTIDO")||line.startsWith("B12_REVISAR_EQUIPOS_CSV")||line.startsWith("B12_REVISAR_CSV_NO_GENERADO")||line.contains("ERROR")||line.contains("B12_AUTO_INCOMPLETO")||line.contains("INCOMPLETO")||line.startsWith("A61_RESULT")||line.startsWith("A61_MAPPING_CONFLICT")||line.startsWith("A62_APPLIED")||line.startsWith("B3_DONE")||line.startsWith("B3_QUEUE_SUMMARY")||line.startsWith("B3_QUEUE_ISSUE")||line.startsWith("B4_DONE")||line.startsWith("FIN ")||line.startsWith("Partidos elegibles")||line.startsWith("Peticiones realizadas")||line.startsWith("B12_AUTO_CUBIERTO")||line.startsWith("B12_AUTO_WINDOW")||line.startsWith("B12_AUTO_ALERTA")||line.startsWith("HTTP 429")||line.startsWith("  AVISO_FECHA_TC_LS"))events.accept(line);
                        if(line.contains("ERROR") || line.contains(" FAILED") || line.startsWith("Exception in thread") ||
                                line.startsWith("B12_AUTO_INCOMPLETO") || line.startsWith("STOP:")){
                            result.failed=true;result.reason=line;
                        }
                    }
                }
                result.exit=p.waitFor();child=null;
                if(cancelled)throw new InterruptedException("Interrumpido por usuario");
                if(result.exit!=0)throw new IOException(cls+" termino con codigo "+result.exit+"; "+result.reason);
                return result;
            }
            private List<String> opts(String... parts){return Arrays.asList(parts);}
            private Path selectConfig(Path base,Path dir,String tc)throws Exception{
                Properties p=new Properties();try(InputStream in=Files.newInputStream(base)){p.load(in);}
                LeagueMappingRegistry.augmentSelected(p,tc);
                Path folder=dir.resolve("target/block2-simple/config");Files.createDirectories(folder);
                Path path=folder.resolve("tc-"+tc+".properties");
                try(OutputStream o=Files.newOutputStream(path)){p.store(o,"Seleccion del Bloque 2 simplificado");}
                return path;
            }
            private void calendar(Choice l,Path dir,Path exe,String cp,Path sel,boolean force,BufferedWriter out,
                                  Consumer<String> events,Result r)throws Exception{
                String today=LocalDate.now(MADRID).toString();
                String cycle=today;
                if(force){
                    // Forzar: ciclo nuevo para no reutilizar paginas DONE del refresco ordinario.
                    LocalDateTime clock=LocalDateTime.now(MADRID);
                    int n=clock.getHour()*3600+clock.getMinute()*60+clock.getSecond();
                    cycle=today+"-r"+(2+(n%998));
                }
                Run run=process(dir,exe,cp,"com.footiqo.totalcorner.LeagueScheduleRefreshRunner",
                    opts("--config="+sel,"--league-ids="+l.id,"--from-page=1","--max-pages=30",
                        "--auto-window-days=60","--run-id="+cycle,"--execute"),out,events,true);
                String finish=run.line("FIN B1.2");
                if(run.failed || !finish.contains("ligas_confirmadas=1/1"))
                    throw new IOException("Calendario sin cobertura confirmada: "+(run.reason.isEmpty()?finish:run.reason));
                r.calendar="Verificado";
                if (run.has("B12_REVISAR_PARTIDO")) {
                    int count = 0;
                    String csv = "";
                    for (String line : run.output) {
                        if (line.startsWith("B12_REVISAR_PARTIDO")) count++;
                        if (line.startsWith("B12_REVISAR_EQUIPOS_CSV="))
                            csv = line.substring("B12_REVISAR_EQUIPOS_CSV=".length());
                    }
                    r.calendar="Verificado / revisar equipos";
                    issue(r,"REVISAR CALENDARIO",count+" partido(s) con equipos TC contradictorios; "
                            + "se han omitido y el resto se ha actualizado. "
                            + (csv.isEmpty()?"Consultar log B1.2":("CSV: " + csv)));
                    events.accept("AVISO B1.2 liga " + l.id + ": " + count
                            + " partido(s) con equipos TC cambiados. "
                            + "Se conserva el registro original; revisar incidencias.");
                }
            }
            private void links(Choice l,Path dir,Path exe,String cp,Path folder,boolean recent,
                               BufferedWriter out,Consumer<String> events,Result r)throws Exception{
                LocalDate now=LocalDate.now(MADRID);
                LocalDate from=recent?now.minusDays(60):LocalDate.of(2015,1,1);
                LocalDate to=now.plusDays(1);
                Path csv=folder.resolve("a61-tc"+l.id+"-"+LocalDateTime.now(MADRID).format(STAMP)+".csv");
                Run preview=process(dir,exe,cp,"com.footiqo.manager.A61MatchPreviewRunner",
                    opts("--ls-league-id="+l.ls,"--tc-league-id="+l.id,"--from="+from,
                            "--to-exclusive="+to,"--tolerance-minutes=5","--output="+csv),out,events,false);
                if(preview.failed||!preview.has("A61_RESULT"))throw new IOException("A6.1 no se ha validado: "+preview.reason);
                String[] cols=preview.line("A61_RESULT").split("\\t");
                if(cols.length<4)throw new IOException("A61_RESULT incompleto");
                int safe=Integer.parseInt(cols[3]);
                if(safe>0){
                    Path audit=folder.resolve("a62-audit-tc"+l.id+"-"+LocalDateTime.now(MADRID).format(STAMP)+".csv");
                    Run apply=process(dir,exe,cp,"com.footiqo.manager.A62MatchLinksRunner",
                        opts("--mode=APPLY","--ls-league-id="+l.ls,"--tc-league-id="+l.id,
                           "--from="+from,"--to-exclusive="+to,"--tolerance-minutes=5",
                           "--csv="+csv,"--expected="+safe,"--audit="+audit),out,events,false);
                    if(apply.failed || !apply.has("A62_APPLIED\t"+safe))
                        throw new IOException("Enlaces no confirmados: "+apply.reason);
                }
                r.links=Integer.toString(safe);
                // Los casos inciertos nunca se autoenlazan; quedan en CSV A61 para su revision.
                if(cols.length>4&&Integer.parseInt(cols[4])>0)
                    issue(r,"REVISAR CANDIDATOS","Candidatos ambiguos en A61");
                if(preview.has("A61_MAPPING_CONFLICT")){
                    issue(r,"REVISAR MAPPING EQUIPOS",
                        "Asociacion TC/LS ambigua dentro de la liga; se han omitido esos equipos");
                }
            }
            /** Auditoria de trabajos de los ultimos dias: sin API y sin escrituras. */
            private QueueState queue(Choice l,Path dir,Path exe,String cp,BufferedWriter out,
                                     Consumer<String> events)throws Exception{
                LocalDate from=LocalDate.now(MADRID).minusDays(60);
                Run checked=process(dir,exe,cp,"com.footiqo.totalcorner.B3DailyQueueAuditRunner",
                    opts("--league="+l.id,"--from-date="+from,"--to-date="+LocalDate.now(MADRID)),out,events,false);
                if(checked.failed||!checked.has("B3_QUEUE_OK"))
                    throw new IOException("Auditoria B3 incompleta: "+checked.reason);
                return QueueState.parse(checked.line("B3_QUEUE_SUMMARY|"));
            }
            private int odds(Choice l,Path dir,Path exe,String cp,boolean recent,int budget,BufferedWriter out,
                             Consumer<String> events,Result r)throws Exception{
                int spent=0;
                QueueState before=null;
                if(recent){
                    before=queue(l,dir,exe,cp,out,events);
                    if(before.expired>0)events.accept("B3 RECUPERACION AUTOMATICA TC "+l.id
                        +": "+before.expired+" trabajo(s) RUNNING con lease vencido (sujetos a intentos restantes)");
                }
                LocalDate now=LocalDate.now(MADRID);
                while(!cancelled&&spent<budget){
                    int limit=Math.min(10,(budget-spent)/2);
                    if(limit<1)break;
                    List<String> args=new ArrayList<String>(opts("--league="+l.id,"--limit="+limit,
                             "--verified-final-only","--execute"));
                    if(recent){args.add("--from="+now.minusDays(60));args.add("--to="+now);}
                    Run call=process(dir,exe,cp,"com.footiqo.totalcorner.LeagueOddsBatchDownloader",args,out,events,true);
                    int selected=numberAfter(call.line("Partidos elegibles en este lote:"),": ");
                    if(call.failed||selected<0)throw new IOException("B3 no confirmo el lote: "+call.reason);
                    if(selected==0)break;
                    int attempts=0;
                    for(String line:call.output)if(line.contains(": HTTP "))attempts++;
                    spent+=attempts;
                    if(call.has("HTTP 429")||call.has("job RETRY")||call.has("se interrumpe el lote")){
                        issue(r,"REINTENTO API","La API indico reintento; se respetan las reservas B3");
                        break;
                    }
                    if(attempts==0){
                        issue(r,"REVISAR JOBS B3","No se consumieron peticiones en el lote seleccionado");
                        break;
                    }
                }
                r.json=Integer.toString(spent);
                if(recent){
                    QueueState after=queue(l,dir,exe,cp,out,events);
                    r.b3=after.done+"/"+(2*after.matches);
                    if(after.ready>0)issue(r,budget==0?"SIN PRESUPUESTO API":"PENDIENTE B3",
                        after.ready+" endpoint(s) B3 recuperables pendientes; reanudar");
                    if(after.running>0)issue(r,"B3 EN EJECUCION",
                        after.running+" endpoint(s) RUNNING con lease activo; no forzar");
                    if(after.waiting>0)issue(r,"B3 REINTENTO EN ESPERA",
                        after.waiting+" endpoint(s) con reintento programado; respetar next_run_at");
                    if(after.blocked>0)issue(r,"B3 BLOQUEADO",
                        after.blocked+" endpoint(s) bloqueados o DONE sin JSON valido; revisar informe");
                    if(before!=null&&before.expired>0)
                        events.accept("B3 RECUPERACION RESULTADO TC "+l.id+": lease_caducado_inicial="
                            +before.expired+" | JSON_validos_antes="+before.done+" | despues="+after.done);
                }else if(budget==0){
                    issue(r,"SIN PRESUPUESTO API","Reanudar descarga historica en otra ejecucion");
                }
                return spent;
            }
            private void coverage(Choice l,Path dir,Path exe,String cp,Path sel,boolean recent,
                                  BufferedWriter out,Consumer<String> events,Result r)throws Exception{
                List<String> controlArgs=new ArrayList<String>(opts("--league-ids="+l.id));
                if(recent)controlArgs.add("--from-date="+LocalDate.now(MADRID).minusDays(60));
                Run control=process(dir,exe,cp,"com.footiqo.manager.B4CoverageControlRunner",
                    controlArgs,out,events,false);
                if(control.failed || control.line("B4_DONE").isEmpty())throw new IOException("Control B4 no confirmado: "+control.reason);
                int saved=0;
                for(int i=0;i<10&&!cancelled;i++){
                    List<String> args=new ArrayList<String>(opts("--config="+sel,"--limit=500","--max-minutes=45","--execute"));
                    if(recent)args.add("--from-date="+LocalDate.now(MADRID).minusDays(60));
                    Run builder=process(dir,exe,cp,"com.footiqo.totalcorner.OddsCoverageBuilder",args,out,events,false);
                    String finish=builder.line("FIN LOTE");
                    if(builder.failed||finish.isEmpty())throw new IOException("B4 sin FIN LOTE: "+builder.reason);
                    int selected=numberAfter(finish,"seleccionados=");
                    int processed=numberAfter(finish,"guardados=");
                    if(selected<0||processed<0)throw new IOException("B4 resumen incompleto: "+finish);
                    saved+=processed;
                    if(selected==0)break;
                    if(processed==0){issue(r,"REVISAR B4","B4 no guardo ningun partido del lote seleccionado");break;}
                }
                r.coverage=Integer.toString(saved);
                List<String> finalArgs=new ArrayList<String>(opts("--league-ids="+l.id));
                if(recent)finalArgs.add("--from-date="+LocalDate.now(MADRID).minusDays(60));
                Run finalCheck=process(dir,exe,cp,"com.footiqo.manager.B4CoverageControlRunner",
                    finalArgs,out,events,false);
                if(finalCheck.failed||finalCheck.line("B4_DONE").isEmpty())
                    throw new IOException("Control final B4 no completado: "+finalCheck.reason);
                String[] done=finalCheck.line("B4_DONE").split("\t");
                if(done.length<8)throw new IOException("B4_DONE incompleto");
                int pending=Integer.parseInt(done[2]),ready=Integer.parseInt(done[5]);
                int waiting=Integer.parseInt(done[6]),blocked=Integer.parseInt(done[7]);
                r.b4Pending=Integer.toString(pending);
                events.accept("B4 RESULTADO TC "+l.id+": pendientes="+pending
                    +" | procesables="+ready+" | esperando_B3="+waiting+" | bloqueados="+blocked);
                if(pending>0)issue(r,"PENDIENTE B3/B4",
                    "B4: "+pending+" pendientes, "+waiting+" esperan JSON, "+blocked
                    +" bloqueados, "+ready+" procesables");
            }
            private void files(Properties props,Path dir,Path exe,String cp,BufferedWriter out,
                               Consumer<String> events)throws Exception{
                String project=props.getProperty("project","").trim();
                String java17=props.getProperty("java17","").trim();
                String exports=props.getProperty("exports","").trim();
                String commercial=props.getProperty("commercial","").trim();
                String archive=props.getProperty("archive","").trim();
                String published=props.getProperty("publishedIds","").trim();
                String exportIds=props.getProperty("exportIds","").trim();
                String current=props.getProperty("current","").trim();
                if(project.isEmpty()||java17.isEmpty()||exports.isEmpty()||commercial.isEmpty()
                   ||archive.isEmpty()||published.isEmpty()||exportIds.isEmpty()||current.isEmpty())
                    throw new IOException("Falta configurar rutas, IDs o Current en B5 antes de generar archivos.");
                Path p=Paths.get(project),j=Paths.get(java17),jar=p.resolve("target/corners-cards-simulator-1.0.0.jar");
                if(!Files.isRegularFile(j)||!Files.isRegularFile(jar))
                    throw new IOException("Falta Java 17 o el JAR compilado de Corners_Cards_Simulator.");
                if(!Files.isRegularFile(p.resolve("pom.xml")))throw new IOException("Ruta del proyecto Java 17 incorrecta");
                Path output=Paths.get(exports),commercialDir=Paths.get(commercial),archiveDir=Paths.get(archive);
                if(!Files.isDirectory(output)||!Files.isDirectory(commercialDir))
                    throw new IOException("Las carpetas B5 no existen");
                if(env("TC_DB_URL").isEmpty()||env("TC_DB_USER").isEmpty()||env("TC_DB_PASSWORD").isEmpty())
                    throw new IOException("Faltan TC_DB_URL, TC_DB_USER o TC_DB_PASSWORD para el Exporter.");
                // Antes de cualquier sustitucion, preservar ZIP comerciales y Coverage anterior.
                B5ArchiveRunner.Result backup=B5ArchiveRunner.run(commercialDir,archiveDir,true,events::accept);
                events.accept(backup.summary());
                String javaCp=jar.toString();
                Run exp=process(p,j,javaCp,"HistoricalOddsExporter",
                    opts("--league-ids="+exportIds,"--seasons=ALL","--mode=UPDATE","--format=BOTH",
                         "--output-dir="+output,"--execute"),out,events,false);
                if(exp.failed||!exp.has("Finished."))throw new IOException("Exporter no termino correctamente: "+exp.reason);
                Run pack=process(p,j,javaCp,"HistoricalOddsPackager",
                    opts("--league-ids="+published,"--current-seasons="+current,
                         "--mode=UPDATE","--source-dir="+output,
                         "--output-dir="+commercialDir,"--execute"),out,events,false);
                if(pack.failed||!pack.has("Finished."))throw new IOException("Packager no termino correctamente: "+pack.reason);
                // Coverage comercial: producir REVISION, verificarla y requerir aprobacion antes de publicar.
                Path review=commercialDir.resolveSibling("coverage-review");
                Files.createDirectories(review);
                Run cov=process(p,j,javaCp,"HistoricalOddsCoverageGenerator",
                    opts("--league-ids="+published,"--seasons=ALL","--source="+output,
                        "--output="+review,"--execute"),out,events,false);
                if(cov.failed||!cov.has("Coverage report generated."))
                    throw new IOException("Coverage de revision no terminado: "+cov.reason);
                Set<Integer> publishedLs=parseIds(published);
                B6ReportVerifier.Result verified=B6ReportVerifier.verify(review,output,publishedLs);
                events.accept(verified.summary());
                events.accept("REVISION NECESARIA: Coverage comercial solo en "+review+"; los 3 informes anteriores no se sustituyen.");
                // Las ligas activadas pero no comercializadas usan rutas completamente independientes.
                Set<Integer> internal=new TreeSet<Integer>();
                for(LeagueMappingRegistry.Association a:LeagueMappingRegistry.load().values())
                    if(a.updates&&!publishedLs.contains(Integer.parseInt(a.lsId)))internal.add(Integer.parseInt(a.lsId));
                if(!internal.isEmpty()){
                    String ids=joinIds(internal);
                    Path internalZips=output.resolveSibling("historical-odds-exports-no-comerciales");
                    Path internalCoverage=commercialDir.resolveSibling("coverage-no-comerciales");
                    Files.createDirectories(internalZips);Files.createDirectories(internalCoverage);
                    Run e2=process(p,j,javaCp,"HistoricalOddsExporter",
                        opts("--league-ids="+ids,"--seasons=ALL","--mode=UPDATE","--format=BOTH",
                            "--output-dir="+internalZips,"--execute"),out,events,false);
                    if(e2.failed||!e2.has("Finished."))throw new IOException("Exporter interno incompleto: "+e2.reason);
                    Run c2=process(p,j,javaCp,"HistoricalOddsCoverageGenerator",
                        opts("--league-ids="+ids,"--seasons=ALL","--source="+internalZips,
                            "--output="+internalCoverage,"--execute"),out,events,false);
                    if(c2.failed||!c2.has("Coverage report generated."))
                        throw new IOException("Coverage interno incompleto: "+c2.reason);
                    B6ReportVerifier.Result checked=B6ReportVerifier.verify(internalCoverage,internalZips,internal);
                    events.accept(checked.summary());
                }
                events.accept("ZIP y Coverage locales generados. NO se han publicado archivos en Footiqo ni cambiado Coverage comercial.");
            }
            private Set<Integer> parseIds(String raw)throws IOException{
                Set<Integer> out=new TreeSet<Integer>();
                for(String x:raw.split(",")){
                    String id=x.trim();if(!id.matches("[1-9][0-9]{0,8}"))throw new IOException("ID LS invalido: "+id);
                    out.add(Integer.parseInt(id));
                }
                return out;
            }
            private String joinIds(Set<Integer> ids){StringJoiner b=new StringJoiner(",");for(Integer id:ids)b.add(id.toString());return b.toString();}
            private void csvRow(BufferedWriter w,Result r)throws IOException{
                int i=0;for(String x:new String[]{r.league.id,r.league.name,r.calendar,r.season,r.links,r.json,r.b3,r.coverage,r.b4Pending,r.status,r.detail}){
                    if(i++>0)w.write(',');
                    w.write('"');w.write(scrub(x).replace("\"","\"\""));w.write('"');
                }
                w.write("\r\n");
            }
        }.execute();
    }
}
