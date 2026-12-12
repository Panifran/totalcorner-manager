package com.footiqo.manager;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Verifica ZIP individuales por liga; conserva el verificador legado de bundles sin usarlo en B5. */
public final class B5PackageVerifier {
    private B5PackageVerifier() {}
    /** Comprueba todos los paquetes individuales elegidos, sin exigir bundles. */
    public static String verifyIndividual(Path exports,Path commercial,Set<Integer> selected,
                                          Set<String> currentSeasons) throws IOException {
        if(selected.isEmpty())throw new IOException("No hay ligas seleccionadas");
        int checked=0;
        for(Integer id:selected){
            Path folder=null;
            try(DirectoryStream<Path> dirs=Files.newDirectoryStream(exports)){
                for(Path p:dirs)if(Files.isDirectory(p)&&p.getFileName().toString().matches(id+"_.+")){
                    if(folder!=null)throw new IOException("Carpetas duplicadas de liga LS "+id);
                    folder=p;
                }
            }
            if(folder==null)throw new IOException("No hay carpeta de exportacion para LS "+id);
            String slug=folder.getFileName().toString().substring((id+"_").length());
            for(String kind:new String[]{"Historical","Current"}){
                Path target=commercial.resolve(CommercialPackageNames.zip(id,slug,kind));
                if(!Files.isRegularFile(target))throw new IOException("Falta paquete individual "+target);
                Map<String,Path> expected=new LinkedHashMap<String,Path>();
                try(DirectoryStream<Path> seasons=Files.newDirectoryStream(folder,"*.zip")){
                    for(Path season:seasons){
                        String filename=season.getFileName().toString();
                        if(!filename.matches("\\d{4}(?:_\\d{4})?\\.zip"))continue;
                        String seasonCode=filename.substring(0,filename.length()-4);
                        boolean isCurrent=currentSeasons.contains(seasonCode);
                        if(isCurrent==kind.equals("Current"))expected.put(filename,season);
                    }
                }
                if(expected.isEmpty())throw new IOException("No hay ZIP de temporada "+kind+" en LS "+id);
                try(ZipFile zip=new ZipFile(target.toFile())){
                    if(zip.size()!=expected.size())throw new IOException("Archivos inesperados en "+target);
                    for(Map.Entry<String,Path> e:expected.entrySet()){
                        ZipEntry nested=zip.getEntry(e.getKey());
                        if(nested==null || nested.isDirectory())throw new IOException("Falta ZIP "+e.getKey()+" en "+target);
                        if(nested.getSize()!=Files.size(e.getValue()))throw new IOException("Tamano diferente "+e.getKey());
                        java.security.MessageDigest a=digest(),b=digest();
                        try(java.io.InputStream in=Files.newInputStream(e.getValue());
                            java.io.InputStream embedded=zip.getInputStream(nested)){
                            consume(in,a);consume(embedded,b);
                        }
                        if(!Arrays.equals(a.digest(),b.digest()))throw new IOException("Contenido diferente "+e.getKey()+" en "+target);
                    }
                }
                checked++;
            }
        }
        return "ZIP INDIVIDUALES VERIFICADOS: "+checked+" paquetes para "+selected.size()+" LS (sin requerir bundles)";
    }
    private static java.security.MessageDigest digest(){
        try{return java.security.MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void consume(java.io.InputStream input,java.security.MessageDigest digest)throws IOException {
        byte[] buffer=new byte[65536];int n;while((n=input.read(buffer))!=-1)digest.update(buffer,0,n);
    }

    public static String verify(Path exports, Path commercial, Set<Integer> publishedIds,
                                Set<String> currentSeasons) throws IOException {
        if(publishedIds.isEmpty())throw new IOException("No hay ligas publicadas");
        Map<String,Integer> allowed=new HashMap<String,Integer>();
        for(Integer id:publishedIds) {
            String prefix=id+"_";
            int found=0;
            try(DirectoryStream<Path> all=Files.newDirectoryStream(exports)) {
                for(Path p:all)if(Files.isDirectory(p)&&p.getFileName().toString().startsWith(prefix)) {
                    String slug=p.getFileName().toString().substring(prefix.length());
                    if(allowed.put(slug,id)!=null)throw new IOException("Nombre repetido en ligas: "+slug);
                    found++;
                }
            }
            if(found!=1)throw new IOException("La liga Footiqo "+id+" debe tener exactamente una carpeta de exportacion (encontradas="+found+")");
        }
        String[] types={"Historical","Current"};
        for(String kind:types) {
            Path path=commercial.resolve("Footiqo_Historical_Odds_Bundle_"+kind+".zip");
            if(!Files.isRegularFile(path))throw new IOException("Falta bundle comercial: "+path);
            Set<String> seen=new HashSet<String>();
            try(ZipFile zip=new ZipFile(path.toFile())) {
                Enumeration<? extends ZipEntry> entries=zip.entries();
                while(entries.hasMoreElements()) {
                    ZipEntry entry=entries.nextElement();
                    String name=entry.getName();
                    if(entry.isDirectory())continue;
                    String[] segments=name.split("/",-1);
                    if(segments.length!=2 || !allowed.containsKey(segments[0]) ||
                            !segments[1].matches("\\d{4}(?:_\\d{4})?\\.zip"))
                        throw new IOException("Contenido no autorizado en Bundle_"+kind+": "+name);
                    boolean isCurrent=currentSeasons.contains(segments[1].substring(0,segments[1].length()-4));
                    if(isCurrent!=kind.equals("Current"))throw new IOException("Temporada mal clasificada: "+name);
                    Path original=exports.resolve(allowed.get(segments[0])+"_"+segments[0]).resolve(segments[1]);
                    if(!Files.isRegularFile(original))throw new IOException("ZIP fuente no encontrado: "+original);
                    seen.add(segments[0]);
                }
            }
            if(!seen.equals(allowed.keySet()))
                throw new IOException("Bundle_"+kind+" incompleto: esperado "+allowed.keySet()+", contiene "+seen);
        }
        return "BUNDLES VERIFICADOS: Historical y Current solo contienen "+publishedIds.size()+" ligas publicadas";
    }
}
