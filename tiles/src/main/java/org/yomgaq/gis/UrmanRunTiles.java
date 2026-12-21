package org.yomgaq.gis;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.*;
import java.util.concurrent.*;

/** Offline UrmanRun XYZ tiles; every raster is pre-rendered in Java, never in the browser. */
public final class UrmanRunTiles {
  static final ObjectMapper JSON = new ObjectMapper();
  static final String[] MODES={"now","old","none"};
  static final int BLOCK=4, SIZE=256, HEAT=64, ROOT_BASE=30, FOREST=20000, ENTRIES=20100, DELTA=20200, SELECTED=20300, FLOW=40500, FLOW_ROOT=40600;
  static final int MAX_Z=19;
  static final int PATH_PALETTE=0, HEAT_PALETTE=1, MARK_PALETTE=2, DELTA_PALETTE=3, FLOW_PALETTE=4, SELECTED_FLOW_PALETTE=5;
  static final int[][] PALETTES=palettes();
  static int[][] palettes(){
    int[] path=new int[16];for(int i=1;i<16;i++)path[i]=((int)Math.round(199*i/15.)<<24)|0x1766b0;
    // 80 colour levels and three coverage levels; last four entries are the antialiased outline.
    int[] heat=new int[245];for(int a=0;a<3;a++)for(int i=0;i<80;i++){double t=i/79.;heat[1+a*80+i]=((a+1)*66+1)<<24|((int)Math.round(220-198*t)<<16)|((int)Math.round(244-115*t)<<8)|(int)Math.round(205-155*t);}for(int i=0;i<4;i++)heat[241+i]=((i+1)*64-1)<<24|0x207a45;
    int[] mark={0,0xff12613d,0xf2d8f0aa,0xffe9840b,0xff69736f,0xfff4f5f3};
    int[] diff=new int[33];for(int i=1;i<=16;i++){diff[i]=((int)Math.round(204*i/16.)<<24)|0x2172cc;diff[16+i]=((int)Math.round(204*i/16.)<<24)|0xb22638;}
    int[] flow=new int[16];for(int i=1;i<16;i++)flow[i]=((int)Math.round(235*i/15.)<<24)|0xa13d24;
    int[] selectedFlow=new int[16];for(int i=1;i<16;i++)selectedFlow[i]=((int)Math.round(255*i/15.)<<24)|0x9c321e;
    return new int[][]{path,heat,mark,diff,flow,selectedFlow};
  }
  record Edge(double x1,double y1,double x2,double y2,int root,double[] w,double[] start,double[] end,double[] low,double[] high) {
    Edge(double x1,double y1,double x2,double y2,int root,double[] w){this(x1,y1,x2,y2,root,w,w,w,new double[10],Arrays.stream(w).map(v->v>=1?1:0).toArray());}
  }
  record Entry(double x,double y,double[] w) {}
  record Cell(int x,int y,double[] w) {}
  record Scenario(List<Edge> edges,List<Entry> entries,List<Cell> cells,List<Edge> flowTotal,List<Edge> flowRoots,double[] maximum) {}
  record Bytes(byte[] value) {
    @Override public int hashCode(){return Arrays.hashCode(value);}
    @Override public boolean equals(Object o){return o instanceof Bytes b&&Arrays.equals(value,b.value);}
  }
  static double x(double lon){return (lon+180)/360.;}
  static double y(double lat){double r=Math.toRadians(lat);return (1-Math.log(Math.tan(r)+1/Math.cos(r))/Math.PI)/2;}
  static double lon(double x){return x*360-180;}
  static double lat(double y){return Math.toDegrees(Math.atan(Math.sinh(Math.PI*(1-2*y))));}
  static double[] values(JsonNode a,int start){double[] r=new double[10];for(int k=0;k<10;k++)r[k]=a.get(start+k).asDouble();return r;}
  static Scenario load(Path p)throws IOException{
    JsonNode n=JSON.readTree(p.toFile());List<Edge> e=new ArrayList<>();List<Entry> entries=new ArrayList<>();List<Cell> cells=new ArrayList<>();double[] max=new double[10];Arrays.fill(max,1);
    for(JsonNode a:n.path("edges"))e.add(new Edge(x(a.get(0).asDouble()),y(a.get(1).asDouble()),x(a.get(2).asDouble()),y(a.get(3).asDouble()),a.get(4).asInt(),values(a,5)));
    for(JsonNode a:n.path("entries")){Entry t=new Entry(x(a.get(0).asDouble()),y(a.get(1).asDouble()),values(a,2));entries.add(t);for(int k=0;k<10;k++)max[k]=Math.max(max[k],t.w[k]);}
    for(JsonNode a:n.path("cells"))cells.add(new Cell(a.get(0).asInt(),a.get(1).asInt(),values(a,2)));
    return new Scenario(e,entries,cells,flowEdges(n.path("forestFlowTotal")),flowEdges(n.path("forestFlow")),max);
  }
  static List<Edge> flowEdges(JsonNode rows){List<Edge> result=new ArrayList<>();for(JsonNode a:rows){double xx=x(a.get(0).asDouble()),yy=y(a.get(1).asDouble()),xx2=x(a.get(2).asDouble()),yy2=y(a.get(3).asDouble());int root=a.get(4).asInt();double[] w=values(a,5);result.add(a.size()>=55?new Edge(xx,yy,xx2,yy2,root,w,values(a,15),values(a,25),values(a,35),values(a,45)):new Edge(xx,yy,xx2,yy2,root,w));}return result;}
  static Path2D forest(Path file)throws IOException{
    Path2D p=new Path2D.Double(Path2D.WIND_EVEN_ODD);JsonNode n=JSON.readTree(file.toFile());
    for(JsonNode f:n.path("features")){JsonNode g=f.path("geometry"),c=g.path("coordinates");if(g.path("type").asText().equals("Polygon"))polygon(p,c);else for(JsonNode a:c)polygon(p,a);}
    return p;
  }
  static void polygon(Path2D p,JsonNode rings){for(JsonNode ring:rings){boolean first=true;for(JsonNode q:ring){double px=x(q.get(0).asDouble()),py=y(q.get(1).asDouble());if(first){p.moveTo(px,py);first=false;}else p.lineTo(px,py);}p.closePath();}}
  static long key(int x,int y){return ((long)x<<32)|(y&0xffffffffL);}
  static int kx(long k){return (int)(k>>32);}
  static int ky(long k){return (int)k;}
  static class Tile {
    @SuppressWarnings("unchecked") List<Edge>[] edges=new List[3];
    @SuppressWarnings("unchecked") List<Integer>[] markers=new List[3];
    @SuppressWarnings("unchecked") List<Cell>[] cells=new List[3];
    @SuppressWarnings("unchecked") List<Edge>[] flowTotal=new List[3],flowRoots=new List[3];
    void flow(int m,Edge e,boolean roots){List<Edge>[] a=roots?flowRoots:flowTotal;if(a[m]==null)a[m]=new ArrayList<>();a[m].add(e);}
    boolean forest;
    void edge(int m,Edge e){if(edges[m]==null)edges[m]=new ArrayList<>();edges[m].add(e);}
    void marker(int m,int e){if(markers[m]==null)markers[m]=new ArrayList<>();markers[m].add(e);}
    void cell(int m,Cell e){if(cells[m]==null)cells[m]=new ArrayList<>();cells[m].add(e);}
  }
  interface XY {void accept(int x,int y);}
  static void box(double x1,double y1,double x2,double y2,int z,double pad,XY fn){
    int n=1<<z;double d=pad/SIZE;
    int a=Math.max(0,(int)Math.floor(Math.min(x1,x2)*n-d)),b=Math.min(n-1,(int)Math.floor(Math.max(x1,x2)*n+d));
    int c=Math.max(0,(int)Math.floor(Math.min(y1,y2)*n-d)),e=Math.min(n-1,(int)Math.floor(Math.max(y1,y2)*n+d));
    for(int tx=a;tx<=b;tx++)for(int ty=c;ty<=e;ty++)fn.accept(tx,ty);
  }
  static Map<Long,Tile> index(Scenario[] s,Path2D forest,int z,double dx,double dy){
    Map<Long,Tile> t=new HashMap<>();
    for(int i=0;i<3;i++){final int m=i;for(Edge e:s[i].edges)box(e.x1,e.y1,e.x2,e.y2,z,6,(tx,ty)->t.computeIfAbsent(key(tx,ty),k->new Tile()).edge(m,e));
      for(Edge e:s[i].flowTotal)box(e.x1,e.y1,e.x2,e.y2,z,9,(tx,ty)->t.computeIfAbsent(key(tx,ty),k->new Tile()).flow(m,e,false));
      for(Edge e:s[i].flowRoots)box(e.x1,e.y1,e.x2,e.y2,z,9,(tx,ty)->t.computeIfAbsent(key(tx,ty),k->new Tile()).flow(m,e,true));
      for(int j=0;j<s[i].entries.size();j++){final int id=j;Entry e=s[i].entries.get(j);box(e.x,e.y,e.x,e.y,z,13,(tx,ty)->t.computeIfAbsent(key(tx,ty),k->new Tile()).marker(m,id));}
    }
    // Difference tiles include cells present in either simulated scenario or reference.
    for(int m=1;m<3;m++){final int mode=m;Map<Long,Cell> cells=new HashMap<>();for(Cell c:s[0].cells){double[] neg=c.w.clone();for(int k=0;k<10;k++)neg[k]=-neg[k];cells.put(key(c.x,c.y),new Cell(c.x,c.y,neg));}
      for(Cell c:s[m].cells){Cell a=cells.computeIfAbsent(key(c.x,c.y),k->new Cell(c.x,c.y,new double[10]));for(int k=0;k<10;k++)a.w[k]+=c.w[k];}
      for(Cell c:cells.values()){if(Arrays.stream(c.w).allMatch(v->Math.abs(v)<.01))continue;double a=49.1+c.x*dx,b=55.8+c.y*dy;box(x(a),y(b),x(a+dx),y(b+dy),z,0,(tx,ty)->t.computeIfAbsent(key(tx,ty),k->new Tile()).cell(mode,c));}
    }
    Rectangle2D b=forest.getBounds2D();int n=1<<z;box(b.getMinX(),b.getMinY(),b.getMaxX(),b.getMaxY(),z,2,(tx,ty)->{if(forest.intersects((tx-.008)/n,(ty-.008)/n,1.016/n,1.016/n))t.computeIfAbsent(key(tx,ty),k->new Tile()).forest=true;});
    return t;
  }
  // PNGs use indexed colours and transparency. Encoding is deterministic and independent of a display.
  static void chunk(DataOutputStream out,String name,byte[] data)throws IOException{
    byte[] type=name.getBytes(java.nio.charset.StandardCharsets.US_ASCII);CRC32 crc=new CRC32();crc.update(type);crc.update(data);
    out.writeInt(data.length);out.write(type);out.write(data);out.writeInt((int)crc.getValue());
  }
  static byte[] png(byte[] pix,int size,int palette)throws IOException{
    int[] colors=PALETTES[palette];ByteArrayOutputStream result=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(result);
    out.writeLong(0x89504e470d0a1a0aL);ByteArrayOutputStream head=new ByteArrayOutputStream();DataOutputStream h=new DataOutputStream(head);h.writeInt(size);h.writeInt(size);h.write(new byte[]{8,3,0,0,0});chunk(out,"IHDR",head.toByteArray());
    byte[] rgb=new byte[colors.length*3],alpha=new byte[colors.length];for(int i=0;i<colors.length;i++){int c=colors[i];rgb[i*3]=(byte)(c>>16);rgb[i*3+1]=(byte)(c>>8);rgb[i*3+2]=(byte)c;alpha[i]=(byte)(c>>24);}chunk(out,"PLTE",rgb);chunk(out,"tRNS",alpha);
    ByteArrayOutputStream comp=new ByteArrayOutputStream();Deflater def=new Deflater(3);try(DeflaterOutputStream zip=new DeflaterOutputStream(comp,def)){for(int r=0;r<size;r++){zip.write(0);zip.write(pix,r*size,size);}}finally{def.end();}
    chunk(out,"IDAT",comp.toByteArray());chunk(out,"IEND",new byte[0]);out.close();return result.toByteArray();
  }
  static class Pack {
    final List<byte[]> frames=new ArrayList<>();final Map<Bytes,Integer> lookup=new HashMap<>();final List<int[]> refs=new ArrayList<>();
    int frame(byte[] pixels,int size,int palette)throws IOException{boolean nz=false;for(byte b:pixels)if(b!=0){nz=true;break;}if(!nz)return -1;return framePng(png(pixels,size,palette));}
    int framePng(byte[] bytes){Bytes k=new Bytes(bytes);Integer old=lookup.get(k);if(old!=null)return old;int i=frames.size();frames.add(bytes);lookup.put(k,i);return i;}
    void ref(int tile,int opt,int frame){if(frame>=0)refs.add(new int[]{tile,opt,frame});}
    long write(Path file)throws IOException{if(refs.isEmpty())return 0;Files.createDirectories(file.getParent());try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))){out.writeInt(0x55525431);out.writeInt(refs.size());out.writeInt(frames.size());for(int[] r:refs)for(int v:r)out.writeInt(v);for(byte[] b:frames){out.writeInt(b.length);out.write(b);}}return Files.size(file);}
  }
  static double px(double p,int n,int t){return (p*n-t)*SIZE;}
  static BufferedImage gray(int size){return new BufferedImage(size,size,BufferedImage.TYPE_BYTE_GRAY);}
  static byte[] pixels(BufferedImage b){return ((DataBufferByte)b.getRaster().getDataBuffer()).getData();}
  static Graphics2D pen(BufferedImage b,boolean aa){Graphics2D g=b.createGraphics();g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,aa?RenderingHints.VALUE_ANTIALIAS_ON:RenderingHints.VALUE_ANTIALIAS_OFF);return g;}
  static int width(Edge e,Scenario s,int k){return e.w[k]<=0?0:1+Math.min(15,(int)Math.round(14*Math.sqrt(Math.min(1,e.w[k]/s.maximum[k]))));}
  static int[] widths(List<Edge> e,Scenario s,int k){int[] a=new int[e.size()];for(int i=0;i<a.length;i++)a[i]=width(e.get(i),s,k);return a;}
  static int stroke(Pack pack,List<Edge> es,int[] widths,int tx,int ty,int n)throws IOException{return stroke(pack,es,widths,tx,ty,n,PATH_PALETTE);}
  static int stroke(Pack pack,List<Edge> es,int[] widths,int tx,int ty,int n,int palette)throws IOException{
    Path2D[] paths=new Path2D[16];boolean any=false;for(int i=0;i<es.size();i++){if(widths[i]==0)continue;int b=widths[i]-1;Edge e=es.get(i);if(paths[b]==null)paths[b]=new Path2D.Double();paths[b].moveTo(px(e.x1,n,tx),px(e.y1,n,ty));paths[b].lineTo(px(e.x2,n,tx),px(e.y2,n,ty));any=true;}if(!any)return -1;
    BufferedImage im=gray(SIZE);Graphics2D g=pen(im,true);g.setColor(Color.WHITE);for(int i=0;i<16;i++)if(paths[i]!=null){g.setStroke(new BasicStroke((float)(.7+.5*i),BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));g.draw(paths[i]);}g.dispose();byte[] raw=pixels(im);for(int i=0;i<raw.length;i++)raw[i]=(byte)(((raw[i]&255)+8)/17);return pack.frame(raw,SIZE,palette);
  }
  static void trees(Pack p,int at,int tx,int ty,int n,Scenario s,List<Edge> es,int mode)throws IOException{
    if(es==null)return;Map<Integer,List<Edge>> roots=new HashMap<>();for(Edge e:es)roots.computeIfAbsent(e.root,a->new ArrayList<>()).add(e);
    int[] prior=null;int last=-1;int[] all=new int[10];
    for(int k=0;k<10;k++){int[] w=widths(es,s,k);if(!Arrays.equals(w,prior)){last=stroke(p,es,w,tx,ty,n);prior=w;}all[k]=last;p.ref(at,mode*10+k,last);}
    for(var e:roots.entrySet()){int root=e.getKey();if(root<0||root>=s.entries.size())throw new IOException("Invalid root "+root);prior=null;last=-1;for(int k=0;k<10;k++){if(roots.size()==1)last=all[k];else{int[] w=widths(e.getValue(),s,k);if(!Arrays.equals(w,prior)){last=stroke(p,e.getValue(),w,tx,ty,n);prior=w;}}p.ref(at,ROOT_BASE+root*30+mode*10+k,last);}}
  }
  // Fixed physical flow scale, shared across zooms, bands and scenarios.
  // At 40,000, retain the former selected 7.5 px and aggregate 5.7 px widths.
  static double flowStroke(double w,boolean selected){return Math.min(11,.35+((selected?7.5:5.7)-.35)*Math.sqrt(Math.max(0,w)/40000.));}
  static double logFlow(double a,double b,double t){if(t<=0)return a;if(t>=1)return b;return Math.exp((1-t)*Math.log(Math.max(1e-300,a))+t*Math.log(Math.max(1e-300,b)));}
  static double fractionAtOne(double a,double b){return Math.max(0,Math.min(1,-Math.log(Math.max(1e-300,a))/(Math.log(Math.max(1e-300,b))-Math.log(Math.max(1e-300,a)))));}
  static void paintSpan(Graphics2D g,Edge e,int tx,int ty,int n,double from,double to,double a,double b,boolean selected){
    if(!(to>from))return;
    double x=px(e.x1,n,tx),y=px(e.y1,n,ty),dx=(e.x2-e.x1)*n*SIZE,dy=(e.y2-e.y1)*n*SIZE;
    double length=Math.hypot(dx,dy);if(length<1e-12)return;
    // Subpixel geographic spans get a small point, never an invented long line.
    if(length*(to-from)<.65){double t=(from+to)/2,w=Math.max(.8,flowStroke(logFlow(a,b,.5),selected));g.fill(new Ellipse2D.Double(x+dx*t-w/2,y+dy*t-w/2,w,w));return;}
    double nx=-dy/length,ny=dx/length;
    int pieces=Math.max(1,Math.min(16,(int)Math.ceil(Math.abs(flowStroke(a,selected)-flowStroke(b,selected))/.4)));
    for(int i=0;i<pieces;i++){double u=i/(double)pieces,v=(i+1)/(double)pieces,t=from+(to-from)*u,r=from+(to-from)*v;
      double x0=x+dx*t,y0=y+dy*t,x1=x+dx*r,y1=y+dy*r,h0=flowStroke(logFlow(a,b,u),selected)/2,h1=flowStroke(logFlow(a,b,v),selected)/2;
      Path2D poly=new Path2D.Double();poly.moveTo(x0+nx*h0,y0+ny*h0);poly.lineTo(x1+nx*h1,y1+ny*h1);poly.lineTo(x1-nx*h1,y1-ny*h1);poly.lineTo(x0-nx*h0,y0-ny*h0);poly.closePath();g.fill(poly);
      // Round joins only; the terminal cut remains at its computed position.
      if(i==0&&from==0)g.fill(new Ellipse2D.Double(x0-h0,y0-h0,2*h0,2*h0));if(i==pieces-1&&to==1)g.fill(new Ellipse2D.Double(x1-h1,y1-h1,2*h1,2*h1));
    }
  }
  static void paintSample(Graphics2D g,Edge e,int tx,int ty,int n,double from,double to,double a,double b,boolean selected){
    if(a<=1&&b<=1)return;
    if(a<1){from=from+(to-from)*fractionAtOne(a,b);a=1;}else if(b<1){to=from+(to-from)*fractionAtOne(a,b);b=1;}
    paintSpan(g,e,tx,ty,n,from,to,a,b,selected);
  }
  static int flowFrame(Pack p,List<Edge> es,int tx,int ty,int n,int k,boolean selected)throws IOException{
    BufferedImage im=gray(SIZE);Graphics2D g=pen(im,true);g.setColor(Color.WHITE);
    for(Edge e:es){if(e.root>=0){double lo=e.low[k],hi=e.high[k];if(hi>lo)paintSpan(g,e,tx,ty,n,lo,hi,lo>0?1:e.start[k],hi<1?1:e.end[k],selected);}
      else {paintSample(g,e,tx,ty,n,0,.5,e.start[k],e.w[k],selected);paintSample(g,e,tx,ty,n,.5,1,e.w[k],e.end[k],selected);}}
    g.dispose();byte[] raw=pixels(im);for(int i=0;i<raw.length;i++)raw[i]=(byte)(((raw[i]&255)+8)/17);return p.frame(raw,SIZE,selected?SELECTED_FLOW_PALETTE:FLOW_PALETTE);
  }
  static boolean sameFlow(List<Edge> es,int a,int b){if(a<0)return false;for(Edge e:es)if(e.w[a]!=e.w[b]||e.start[a]!=e.start[b]||e.end[a]!=e.end[b]||e.low[a]!=e.low[b]||e.high[a]!=e.high[b])return false;return true;}
  static double[] flowMaximum(Scenario[] scenarios){double[] max=new double[10];Arrays.fill(max,1);for(Scenario s:scenarios){for(Entry e:s.entries)for(int k=0;k<10;k++)max[k]=Math.max(max[k],e.w[k]);for(Edge e:s.flowTotal)for(int k=0;k<10;k++)max[k]=Math.max(max[k],Math.max(e.start[k],e.end[k]));}return max;}
  static void flowLayer(Pack p,int at,int tx,int ty,int n,List<Edge> total,List<Edge> roots,int mode,double[] scale)throws IOException{
    if(total!=null)flowSeries(p,at,tx,ty,n,total,FLOW+mode*10,false);
    if(roots!=null){Map<Integer,List<Edge>> byRoot=new HashMap<>();for(Edge e:roots)byRoot.computeIfAbsent(e.root,i->new ArrayList<>()).add(e);
      for(var e:byRoot.entrySet())flowSeries(p,at,tx,ty,n,e.getValue(),FLOW_ROOT+e.getKey()*30+mode*10,true);}
  }
  static void flowSeries(Pack p,int at,int tx,int ty,int n,List<Edge> es,int opt,boolean selected)throws IOException{
    int prior=-1,last=-1;for(int k=0;k<10;k++){if(!sameFlow(es,prior,k)){last=flowFrame(p,es,tx,ty,n,k,selected);prior=k;}p.ref(at,opt+k,last);}
  }
  static IndexColorModel palette(int id){int[] colors=PALETTES[id];return new IndexColorModel(8,colors.length,colors,0,true,0,DataBuffer.TYPE_BYTE);}
  static BufferedImage indexed(int size,int id){return new BufferedImage(size,size,BufferedImage.TYPE_BYTE_INDEXED,palette(id));}
  static Color color(int id,int i){return new Color(PALETTES[id][i],true);}
  static int marker(Pack p,List<Integer> ids,Scenario s,int k,int selected,int tx,int ty,int n)throws IOException{
    BufferedImage im=indexed(SIZE,MARK_PALETTE);Graphics2D g=pen(im,false);g.setComposite(AlphaComposite.Src);
    for(int i:ids.stream().sorted(Comparator.comparingDouble(i->s.entries.get(i).w[k])).toList()){Entry e=s.entries.get(i);double w=e.w[k];double r=w<=0?2.5:3+8*Math.sqrt(w/s.maximum[k]),u=px(e.x,n,tx),v=px(e.y,n,ty);g.setColor(color(MARK_PALETTE,selected==i?3:w<=0?4:1));g.fill(new Ellipse2D.Double(u-r-1,v-r-1,2*r+2,2*r+2));g.setColor(color(MARK_PALETTE,w<=0?5:2));g.fill(new Ellipse2D.Double(u-r+1,v-r+1,2*r-2,2*r-2));}
    g.dispose();return p.frame(pixels(im),SIZE,MARK_PALETTE);
  }
  static void markers(Pack p,int at,int tx,int ty,int n,Scenario s,List<Integer> ids,int m)throws IOException{
    if(ids==null)return;for(int k=0;k<10;k++){p.ref(at,ENTRIES+m*10+k,marker(p,ids,s,k,-1,tx,ty,n));for(int id:ids)p.ref(at,SELECTED+id*30+m*10+k,marker(p,List.of(id),s,k,id,tx,ty,n));}
  }
  static void delta(Pack p,int at,int tx,int ty,int n,List<Cell> cells,int mode,double dx,double dy)throws IOException{
    if(cells==null)return;for(int k=0;k<10;k++){BufferedImage im=indexed(HEAT,DELTA_PALETTE);Graphics2D g=pen(im,false);g.setComposite(AlphaComposite.Src);
      for(Cell c:cells){double v=c.w[k];if(Math.abs(v)<.01)continue;double a=49.1+c.x*dx,b=55.8+c.y*dy;int bin=Math.min(16,Math.max(1,(int)Math.round(Math.min(.8,.18+Math.log1p(Math.abs(v))*.08)*20)));g.setColor(color(DELTA_PALETTE,bin+(v<0?16:0)));double x1=(x(a)*n-tx)*HEAT,x2=(x(a+dx)*n-tx)*HEAT,y1=(y(b+dy)*n-ty)*HEAT,y2=(y(b)*n-ty)*HEAT;if(n<=4096){x1=Math.floor(x1);y1=Math.floor(y1);x2=Math.max(x1+1,x2);y2=Math.max(y1+1,y2);}g.fill(new Rectangle2D.Double(x1,y1,x2-x1,y2-y1));}
      g.dispose();p.ref(at,DELTA+mode*10+k,p.frame(pixels(im),HEAT,DELTA_PALETTE));}
  }
  static class HeatGrid {
    final double step=8./(1<<22);final double x0,y0;final int w,h;final float[][] grid;
    final byte[][] solid=new byte[80][];
    HeatGrid(Path2D forest,Scenario[] scenarios)throws IOException{
      Rectangle2D r=forest.getBounds2D();x0=r.getMinX()-step;y0=r.getMinY()-step;w=(int)Math.ceil(r.getWidth()/step)+3;h=(int)Math.ceil(r.getHeight()/step)+3;grid=new float[30][w*h];
      for(int i=0;i<80;i++){byte[] p=new byte[SIZE*SIZE];Arrays.fill(p,(byte)(161+i));solid[i]=png(p,SIZE,HEAT_PALETTE);}
      for(int m=0;m<3;m++){Scenario s=scenarios[m];double[] elon=s.entries.stream().mapToDouble(e->lon(e.x)).toArray(),elat=s.entries.stream().mapToDouble(e->lat(e.y)).toArray();for(int j=0;j<h;j++)for(int i=0;i<w;i++){
        double lo=lon(x0+i*step),la=lat(y0+j*step);double[] sum=new double[10];for(int q=0;q<s.entries.size();q++){Entry e=s.entries.get(q);double a=(lo-elon[q])*62500,b=(la-elat[q])*111320,dd=a*a+b*b;if(dd>490000*25)continue;double f=Math.exp(-dd/980000.);for(int k=0;k<10;k++)sum[k]+=e.w[k]*f;}
        for(int k=0;k<10;k++)grid[m*10+k][j*w+i]=(float)Math.min(1,Math.log1p(sum[k])/Math.log1p(s.maximum[k]*2));
      }}
    }
    static int bin(float t){return Math.min(79,Math.max(0,Math.round(79*t)));}
    static float mix(float a,float b,float t){return a+(b-a)*t;}
    int cell(double t,int count){return Math.max(0,Math.min(count-2,(int)Math.floor(t)));}
    float frac(double t,int i){return (float)Math.max(0,Math.min(1,t-i));}
    float sample(float[] field,double gx,double gy){int i=cell(gx,w),j=cell(gy,h);float a=frac(gx,i),b=frac(gy,j);int q=j*w+i;return mix(mix(field[q],field[q+1],a),mix(field[q+w],field[q+w+1],a),b);}
    int uniform(float[] field,double xa,double xb,double ya,double yb){
      // extrema of a piecewise bilinear surface lie at its clipped cell corners.
      if(xb-xa>16||yb-ya>16)return -1;
      int c=bin(sample(field,xa,ya));
      for(double yy=ya;;yy=Math.min(yb,Math.floor(yy)+1)){for(double xx=xa;;xx=Math.min(xb,Math.floor(xx)+1)){if(bin(sample(field,xx,yy))!=c)return -1;if(xx>=xb)break;}if(yy>=yb)break;}return c;
    }
    void draw(Pack p,int at,int tx,int ty,int n,Path2D forest)throws IOException{
      double pad=2.0/SIZE/n;boolean full=forest.contains(tx/(double)n-pad,ty/(double)n-pad,1.0/n+2*pad,1.0/n+2*pad);
      byte[] mask=null,line=null;boolean any=full;
      if(!full){
        BufferedImage im=gray(SIZE),outline=gray(SIZE);AffineTransform tr=new AffineTransform(SIZE*n,0,0,SIZE*n,-(double)tx*SIZE,-(double)ty*SIZE);Shape shape=tr.createTransformedShape(forest);
        Graphics2D g=pen(im,true);g.setColor(Color.WHITE);g.fill(shape);g.dispose();g=pen(outline,true);g.setColor(Color.WHITE);g.setStroke(new BasicStroke(1.35f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));g.draw(shape);g.dispose();mask=pixels(im);line=pixels(outline);
        for(int q=0;q<mask.length;q++)if(mask[q]!=0||line[q]!=0){any=true;break;}
        if(!any&&n<=1024){Rectangle2D b=forest.getBounds2D();int i=(int)((b.getCenterX()*n-tx)*SIZE),j=(int)((b.getCenterY()*n-ty)*SIZE);if(i>=0&&i<SIZE&&j>=0&&j<SIZE){mask[j*SIZE+i]=(byte)255;any=true;}}
      }
      if(!any)return;
      int[] ix=new int[SIZE],iy=new int[SIZE];float[] fx=new float[SIZE],fy=new float[SIZE];double xa=((tx+.5/SIZE)/n-x0)/step,xb=((tx+1-.5/SIZE)/n-x0)/step,ya=((ty+.5/SIZE)/n-y0)/step,yb=((ty+1-.5/SIZE)/n-y0)/step;
      for(int i=0;i<SIZE;i++){double gx=xa+(xb-xa)*i/(SIZE-1),gy=ya+(yb-ya)*i/(SIZE-1);ix[i]=cell(gx,w);iy[i]=cell(gy,h)*w;fx[i]=frac(gx,ix[i]);fy[i]=frac(gy,iy[i]/w);}
      Map<Bytes,Integer> seen=new HashMap<>();for(int k=0;k<30;k++){
        float[] field=grid[k];int c=full?uniform(field,xa,xb,ya,yb):-1;if(c>=0){p.ref(at,FOREST+k,p.framePng(solid[c]));continue;}
        byte[] raw=new byte[SIZE*SIZE];for(int j=0;j<SIZE;j++){int off=j*SIZE,row=iy[j];float v=fy[j];for(int i=0;i<SIZE;i++){int q=off+i;if(!full){int l=line[q]&255;if(l>=32){raw[q]=(byte)(241+Math.min(3,(l-1)/64));continue;}if(mask[q]==0)continue;}
          int z=row+ix[i];int bin=bin(mix(mix(field[z],field[z+1],fx[i]),mix(field[z+w],field[z+w+1],fx[i]),v));int alpha=full?2:Math.min(2,((mask[q]&255)-1)/85);raw[q]=(byte)(1+alpha*80+bin);
        }}
        Bytes a=new Bytes(raw);Integer f=seen.get(a);if(f==null){f=p.frame(raw,SIZE,HEAT_PALETTE);seen.put(a,f);}p.ref(at,FOREST+k,f);
      }
    }
  }
  record PackResult(String name,long bytes,int frames,int refs){}
  static PackResult renderBlock(Map.Entry<Long,List<Long>> block,Map<Long,Tile> tiles,int z,int n,Scenario[] s,HeatGrid heat,Path2D forest,double dx,double dy,Path dest,double[] flowScale)throws IOException{
    int bx=kx(block.getKey()),by=ky(block.getKey());Pack p=new Pack();block.getValue().sort(Long::compare);
    for(long k:block.getValue()){int tx=kx(k),ty=ky(k),at=(ty%BLOCK)*BLOCK+tx%BLOCK;Tile t=tiles.get(k);
      if(t.forest)heat.draw(p,at,tx,ty,n,forest);
      for(int m=0;m<3;m++){trees(p,at,tx,ty,n,s[m],t.edges[m],m);flowLayer(p,at,tx,ty,n,t.flowTotal[m],t.flowRoots[m],m,flowScale);markers(p,at,tx,ty,n,s[m],t.markers[m],m);if(m>0)delta(p,at,tx,ty,n,t.cells[m],m,dx,dy);}
    }String name=bx+"-"+by;return new PackResult(name,p.write(dest.resolve("z"+z).resolve(name+".bin")),p.frames.size(),p.refs.size());
  }
  static ObjectNode metadata(Path src,JsonNode manifest)throws IOException{
    ObjectNode out=JSON.createObjectNode();out.set("calculation",manifest);ObjectNode modes=out.putObject("modes");
    for(String m:MODES){JsonNode a=JSON.readTree(src.resolve(m+".json").toFile());ObjectNode d=modes.putObject(m);d.set("entries",a.get("entries"));d.set("cells",a.get("cells"));}return out;
  }
  static void run(Path src,Path dest,int min,int max)throws Exception{
    Files.createDirectories(dest);Scenario[] s=new Scenario[3];for(int i=0;i<3;i++)s[i]=load(src.resolve(MODES[i]+".json"));
    if(Arrays.stream(s).anyMatch(a->a.entries.size()>665))throw new IOException("Root option range overlaps forest");
    Path2D forest=forest(src.resolve("forest.geojson"));JsonNode manifest=JSON.readTree(src.resolve("manifest.json").toFile());double dx=manifest.path("lonStep").asDouble(),dy=manifest.path("latStep").asDouble();HeatGrid heat=new HeatGrid(forest,s);
    double[] flowScale=flowMaximum(s);ObjectNode out=metadata(src,manifest);out.set("flowScaleMaximum",JSON.valueToTree(flowScale));out.put("flowWidthScale","sqrt-fixed-40000-tapered");out.put("flowSelectedWidthAt40000Px",7.5);out.put("flowTipWidthPx",flowStroke(1,true));out.put("format","URT1");out.put("block",BLOCK);out.put("minZoom",min);out.put("maxZoom",max);out.put("release",manifest.path("yomgaqCommit").asText()+"-raster-v13-"+manifest.path("crossingProfile").asText("full"));Rectangle2D b=forest.getBounds2D();out.putArray("forestBounds").add(lon(b.getMinX())).add(lat(b.getMaxY())).add(lon(b.getMaxX())).add(lat(b.getMinY()));
    ObjectNode coverage=out.putObject("coverage");long total=0,frames=0,refs=0,packCount=0;
    for(int z=min;z<=max;z++){long start=System.nanoTime();int n=1<<z;Map<Long,Tile> tiles=index(s,forest,z,dx,dy);TreeMap<Long,List<Long>> blocks=new TreeMap<>();
      for(long k:tiles.keySet())blocks.computeIfAbsent(key(kx(k)/BLOCK,ky(k)/BLOCK),a->new ArrayList<>()).add(k);
      ArrayNode active=coverage.putArray(Integer.toString(z));long zb=0,zf=0,zr=0;
      final int level=z;ExecutorService pool=Executors.newFixedThreadPool(Math.min(4,Runtime.getRuntime().availableProcessors()));
      try {List<Future<PackResult>> jobs=new ArrayList<>();for(var block:blocks.entrySet())jobs.add(pool.submit(()->renderBlock(block,tiles,level,n,s,heat,forest,dx,dy,dest,flowScale)));
        for(Future<PackResult> job:jobs){PackResult r=job.get();if(r.bytes>0){active.add(r.name);zb+=r.bytes;zf+=r.frames;zr+=r.refs;packCount++;}}
      }finally{pool.shutdownNow();}total+=zb;frames+=zf;refs+=zr;System.out.printf(Locale.ROOT,"z%d: %d candidate tiles, %d packs, %d PNGs, %d option refs, %.2f MiB, %.1f s%n",z,tiles.size(),active.size(),zf,zr,zb/1048576.,(System.nanoTime()-start)/1e9);
    }
    out.put("packCount",packCount);out.put("pngCount",frames);out.put("optionRefs",refs);out.put("packBytes",total);JSON.writeValue(dest.resolve("metadata.json").toFile(),out);System.out.printf("TOTAL %d bytes %d PNGs %d references%n",total,frames,refs);
  }
  static Pack readWithoutForest(Path path)throws IOException{
    Pack p=new Pack();if(!Files.exists(path))return p;
    try(DataInputStream in=new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))){
      if(in.readInt()!=0x55525431)throw new IOException("Bad pack "+path);int nr=in.readInt(),nf=in.readInt();int[][] refs=new int[nr][3];boolean[] wanted=new boolean[nf];
      for(int[] r:refs){r[0]=in.readInt();r[1]=in.readInt();r[2]=in.readInt();if(r[1]<FOREST||r[1]>=FOREST+30)wanted[r[2]]=true;}
      int[] mapping=new int[nf];for(int i=0;i<nf;i++){int len=in.readInt();if(wanted[i])mapping[i]=p.framePng(in.readNBytes(len));else in.skipNBytes(len);}
      for(int[] r:refs)if(r[1]<FOREST||r[1]>=FOREST+30)p.ref(r[0],r[1],mapping[r[2]]);
    }return p;
  }
  static void replaceForest(Path src,Path old,Path dest)throws Exception{
    if(old.toAbsolutePath().normalize().equals(dest.toAbsolutePath().normalize()))throw new IOException("Use a new output directory");
    ObjectNode out=(ObjectNode)JSON.readTree(old.resolve("metadata.json").toFile());JsonNode manifest=JSON.readTree(src.resolve("manifest.json").toFile());
    if(!out.path("calculation").equals(manifest)||out.path("minZoom").asInt()!=0||out.path("maxZoom").asInt()!=19)throw new IOException("Base calculation/zoom mismatch");
    Scenario[] s=new Scenario[3];for(int i=0;i<3;i++)s[i]=load(src.resolve(MODES[i]+".json"));Path2D forest=forest(src.resolve("forest.geojson"));HeatGrid heat=new HeatGrid(forest,s);Rectangle2D b=forest.getBounds2D();
    JsonNode prior=out.get("coverage");ObjectNode coverage=out.putObject("coverage");long total=0,frames=0,refs=0,packCount=0;
    for(int z=0;z<=MAX_Z;z++){long start=System.nanoTime();final int level=z,n=1<<z;TreeMap<Long,List<Long>> blocks=new TreeMap<>();
      for(JsonNode name:prior.path(Integer.toString(z))){String[] a=name.asText().split("-");blocks.put(key(Integer.parseInt(a[0]),Integer.parseInt(a[1])),new ArrayList<>());}
      box(b.getMinX(),b.getMinY(),b.getMaxX(),b.getMaxY(),z,2,(tx,ty)->{if(forest.intersects((tx-.008)/n,(ty-.008)/n,1.016/n,1.016/n))blocks.computeIfAbsent(key(tx/BLOCK,ty/BLOCK),ignored->new ArrayList<>()).add(key(tx,ty));});
      ArrayNode active=coverage.putArray(Integer.toString(z));ExecutorService pool=Executors.newFixedThreadPool(Math.min(4,Runtime.getRuntime().availableProcessors()));long zb=0,zf=0,zr=0;
      try{List<Future<PackResult>> jobs=new ArrayList<>();for(var block:blocks.entrySet())jobs.add(pool.submit(()->{String name=kx(block.getKey())+"-"+ky(block.getKey());Path rel=Path.of("z"+level,name+".bin");Pack p=readWithoutForest(old.resolve(rel));for(long k:block.getValue()){int tx=kx(k),ty=ky(k);heat.draw(p,(ty%BLOCK)*BLOCK+tx%BLOCK,tx,ty,n,forest);}return new PackResult(name,p.write(dest.resolve(rel)),p.frames.size(),p.refs.size());}));
        for(var job:jobs){PackResult r=job.get();if(r.bytes>0){active.add(r.name);zb+=r.bytes;zf+=r.frames;zr+=r.refs;packCount++;}}
      }finally{pool.shutdownNow();}
      total+=zb;frames+=zf;refs+=zr;System.out.printf(Locale.ROOT,"Forest repair z%d: %d packs, %.2f MiB, %.1f s%n",z,active.size(),zb/1048576.,(System.nanoTime()-start)/1e9);
    }
    out.put("release",manifest.path("yomgaqCommit").asText()+"-raster-v2-forest256");out.put("packCount",packCount);out.put("pngCount",frames);out.put("optionRefs",refs);out.put("packBytes",total);Files.createDirectories(dest);JSON.writeValue(dest.resolve("metadata.json").toFile(),out);
  }
  static void selfTest()throws Exception{
    byte[] b=new byte[256*256];b[0]=15;b[65535]=8;byte[] png=png(b,256,PATH_PALETTE);BufferedImage im=javax.imageio.ImageIO.read(new ByteArrayInputStream(png));if(im.getRGB(0,0)!=PALETTES[0][15]||im.getRGB(255,255)!=PALETTES[0][8]||im.getRGB(1,0)!=0)throw new AssertionError("PNG transparency");
    Pack p=new Pack();int i=p.frame(b,256,0),j=p.frame(b,256,0);if(i!=j||p.frames.size()!=1)throw new AssertionError("PNG dedup");
    if(Math.abs(lat(y(55.8))-55.8)>1e-8||Math.abs(lon(x(49.1))-49.1)>1e-8)throw new AssertionError("projection");
    int n=1<<14,tx=10419,ty=5123;double left=tx/(double)n,top=ty/(double)n;
    Path2D f=new Path2D.Double();f.moveTo(left+0.1/n,top+0.2/n);f.lineTo(left+0.9/n,top+0.35/n);f.lineTo(left+0.3/n,top+0.9/n);f.closePath();
    double[] weights=new double[10];Arrays.fill(weights,100);Scenario sample=new Scenario(List.of(),List.of(new Entry(left+.3/n,top+.4/n,weights)),List.of(),List.of(),List.of(),weights);
    HeatGrid heat=new HeatGrid(f,new Scenario[]{sample,sample,sample});Pack hp=new Pack();heat.draw(hp,0,tx,ty,n,f);if(hp.refs.size()!=30)throw new AssertionError("Forest alternatives");
    BufferedImage hi=javax.imageio.ImageIO.read(new ByteArrayInputStream(hp.frames.get(hp.refs.get(0)[2])));if(hi.getWidth()!=256||hi.getHeight()!=256||hi.getRGB(0,0)!=0||hi.getRGB(100,105)==0)throw new AssertionError("Native forest resolution and mask");
    boolean aa=false;for(int yy=0;yy<SIZE;yy++)for(int xx=0;xx<SIZE;xx++){int alpha=hi.getRGB(xx,yy)>>>24;if(alpha>0&&alpha<190)aa=true;}if(!aa)throw new AssertionError("Forest antialiasing");
    float[] field=new float[heat.w*heat.h];field[1]=1;field[heat.w+1]=1;if(Math.abs(heat.sample(field,.5,.5)-.5)>1e-6)throw new AssertionError("Bilinear forest gradient");
    if(!(flowStroke(1,true)<.4&&flowStroke(100,true)<flowStroke(1000,true)&&flowStroke(4000,true)<flowStroke(40000,true)&&Math.abs(flowStroke(40000,true)-7.5)<1e-9))throw new AssertionError("Entrance caliber scale");
    double[] zero=new double[10];Scenario noDemand=new Scenario(List.of(),List.of(new Entry(left+.3/n,top+.4/n,zero)),List.of(),List.of(),List.of(),weights);
    if(marker(new Pack(),List.of(0),noDemand,0,-1,tx,ty,n)<0)throw new AssertionError("Zero-weight entrance must be visible");
    Pack picked=new Pack();Edge one=new Edge(left+.15/n,top+.5/n,left+.85/n,top+.5/n,0,weights);
    int thin=flowFrame(picked,List.of(one),tx,ty,n,0,false),thick=flowFrame(picked,List.of(one),tx,ty,n,0,true);
    if(thin<0||thick<0||thin==thick)throw new AssertionError("Selected forest route must have a separate high-contrast frame");
    double[] strong=new double[10],weak=new double[10],lo=new double[10],cutHi=new double[10];Arrays.fill(strong,40000);Arrays.fill(weak,.01);Arrays.fill(cutHi,.5);
    Edge taper=new Edge(left+.1/n,top+.5/n,left+.9/n,top+.5/n,0,weak,strong,weak,lo,cutHi);Pack tp=new Pack();int tf=flowFrame(tp,List.of(taper),tx,ty,n,0,true);BufferedImage ti=javax.imageio.ImageIO.read(new ByteArrayInputStream(tp.frames.get(tf)));int wide=0,narrow=0;for(int yy=0;yy<SIZE;yy++){if((ti.getRGB(27,yy)>>>24)>0)wide++;if((ti.getRGB(125,yy)>>>24)>0)narrow++;if((ti.getRGB(180,yy)>>>24)>0)throw new AssertionError("Flow leaked past cutoff");}
    if(wide<=narrow||narrow==0||narrow>3)throw new AssertionError("Tapered end width "+wide+"/"+narrow);
    System.out.println("UrmanRun PNG/projection/dedup, caliber and forest HD tests passed");
  }
  public static void main(String[] args)throws Exception{
    if(args.length==1&&args[0].equals("--self-test")){selfTest();return;}
    if(args.length==4&&args[0].equals("--replace-forest")){replaceForest(Path.of(args[1]),Path.of(args[2]),Path.of(args[3]));return;}
    if(args.length!=2&&args.length!=4)throw new IllegalArgumentException("UrmanRunTiles INPUT_FRESH OUTPUT_TILES [MIN_Z MAX_Z]");
    run(Path.of(args[0]),Path.of(args[1]),args.length==4?Integer.parseInt(args[2]):0,args.length==4?Integer.parseInt(args[3]):MAX_Z);
  }
}

