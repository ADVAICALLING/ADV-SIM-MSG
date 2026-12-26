package com.adv.superfastsms;
import android.Manifest;import android.app.*;import android.content.*;import android.content.pm.PackageManager;
import android.database.Cursor;import android.net.Uri;import android.os.*;import android.provider.ContactsContract;
import android.telephony.*;import android.webkit.*;import android.widget.Toast;
import java.io.*;import java.text.SimpleDateFormat;import java.util.*;
public class MainActivity extends Activity{
 WebView web;SharedPreferences p;volatile boolean running=false;volatile boolean paused=false;volatile int lic=-1;
 String deviceCode(){String id=android.provider.Settings.Secure.getString(getContentResolver(),android.provider.Settings.Secure.ANDROID_ID);
  int h=Math.abs((id==null?"adv":id).hashCode());return "ADV-"+String.format("%06d",h%1000000);}
 String fetchUrl(String u)throws Exception{java.net.HttpURLConnection c=(java.net.HttpURLConnection)new java.net.URL(u).openConnection();
  c.setConnectTimeout(10000);c.setReadTimeout(10000);c.setRequestProperty("Cache-Control","no-cache");
  BufferedReader r=new BufferedReader(new InputStreamReader(c.getInputStream()));StringBuilder s=new StringBuilder();String l;
  while((l=r.readLine())!=null)s.append(l).append("\n");return s.toString();}
 void showNotice(String txt){try{
   android.app.NotificationManager nm=(android.app.NotificationManager)getSystemService(NOTIFICATION_SERVICE);
   if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(new android.app.NotificationChannel(
    "adv","ADV SIM MSG",android.app.NotificationManager.IMPORTANCE_HIGH));
   android.app.Notification.Builder b=Build.VERSION.SDK_INT>=26?
    new android.app.Notification.Builder(this,"adv"):new android.app.Notification.Builder(this);
   b.setSmallIcon(android.R.drawable.ic_dialog_email).setContentTitle("ADV SIM MSG")
    .setContentText(txt).setStyle(new android.app.Notification.BigTextStyle().bigText(txt))
    .setDefaults(android.app.Notification.DEFAULT_ALL).setAutoCancel(true);
   nm.notify(7,b.build());}catch(Exception e){}}
 void checkLicence(){new Thread(()->{try{
   String api=fetchUrl("https://api.github.com/gists/"+Config.GIST_ID+"?t="+System.currentTimeMillis());
   org.json.JSONObject root=new org.json.JSONObject(api);
   String content=root.getJSONObject("files").getJSONObject("licence.json").getString("content");
   org.json.JSONArray arr=new org.json.JSONObject(content).getJSONArray("customers");
   int found=0;String today=new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date());
   for(int i=0;i<arr.length();i++){org.json.JSONObject c=arr.getJSONObject(i);
    if(c.optString("device").equalsIgnoreCase(deviceCode())){
     String exp=c.optString("expiry","");
     boolean expired=!exp.isEmpty()&&today.compareTo(exp)>0;
     found=(c.optString("status").equalsIgnoreCase("ACTIVE")&&!expired)?1:0;
     p.edit().putString("licName",c.optString("name")).putString("licExpiry",exp).apply();}}
   lic=found;p.edit().putInt("lic",found).apply();
   try{org.json.JSONObject nt=new org.json.JSONObject(content).optJSONObject("notice");
    if(nt!=null){String nid=nt.optString("id"),txt=nt.optString("text");
     if(!txt.isEmpty()&&!nid.equals(p.getString("lastNotice",""))){
      p.edit().putString("lastNotice",nid).putString("noticeText",txt).apply();
      showNotice(txt);}}}catch(Exception ex){}
  }catch(Exception e){lic=p.getInt("lic",0);}
  runOnUiThread(()->web.evaluateJavascript("checkLic()",null));}).start();}
 protected void onCreate(Bundle b){super.onCreate(b);p=getSharedPreferences("adv",MODE_PRIVATE);
  if(Build.VERSION.SDK_INT>=23)requestPermissions(new String[]{Manifest.permission.SEND_SMS,
   Manifest.permission.READ_CONTACTS,Manifest.permission.READ_PHONE_STATE,Manifest.permission.READ_PHONE_NUMBERS,
   Manifest.permission.POST_NOTIFICATIONS},1);
  web=new WebView(this);web.getSettings().setJavaScriptEnabled(true);web.getSettings().setDomStorageEnabled(true);
  web.addJavascriptInterface(new Bridge(),"Android");
  web.loadUrl("file:///android_asset/ui.html");setContentView(web);checkLicence();new android.os.Handler().postDelayed(()->{if(lic==1&&!rows("queue").isEmpty())runQueue();},4000);new android.os.Handler().postDelayed(new Runnable(){public void run(){checkLicence();new android.os.Handler().postDelayed(()->{if(lic==1&&!rows("queue").isEmpty())runQueue();},4000);new android.os.Handler().postDelayed(this,20000);}},20000);}
 String today(){return new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date());}
 void resetDay(){if(!today().equals(p.getString("date","")))p.edit().putString("date",today()).putInt("sent0",0).putInt("sent1",0).apply();}
 List<String[]> rows(String key){List<String[]> r=new ArrayList<>();String s=p.getString(key,"");
  if(!s.isEmpty())for(String line:s.split("\n")){String[] a=line.split("\\|",-1);if(a.length>=2)r.add(a);}return r;}
 void saveRows(String key,List<String[]> r){StringBuilder s=new StringBuilder();
  for(String[] a:r){for(int i=0;i<a.length;i++){if(i>0)s.append("|");s.append(a[i]);}s.append("\n");}
  p.edit().putString(key,s.toString()).apply();}
 List<SubscriptionInfo> sims(){try{SubscriptionManager m=(SubscriptionManager)getSystemService(TELEPHONY_SUBSCRIPTION_SERVICE);
  List<SubscriptionInfo> l=m.getActiveSubscriptionInfoList();return l==null?new ArrayList<>():l;}catch(Exception e){return new ArrayList<>();}}
 boolean sendOne(String phone,String msg,int simIdx){try{SmsManager sms;List<SubscriptionInfo> l=sims();
   if(simIdx<l.size()){int id=l.get(simIdx).getSubscriptionId();
    if(Build.VERSION.SDK_INT>=31)sms=getSystemService(SmsManager.class).createForSubscriptionId(id);
    else sms=SmsManager.getSmsManagerForSubscriptionId(id);}
   else sms=SmsManager.getDefault();
   sms.sendMultipartTextMessage(phone,null,sms.divideMessage(msg),null,null);return true;}catch(Exception e){p.edit().putString("lastError",String.valueOf(e)).apply();return false;}}
 void runQueue(){if(running)return;running=true;new Thread(()->{resetDay();
  while(true){while(paused){try{Thread.sleep(1000);}catch(Exception ex){}}List<String[]> q=rows("queue");if(q.isEmpty())break;
   int l0=Math.max(1,p.getInt("limit0",100)),l1=Math.max(1,p.getInt("limit1",100));
   int s0=p.getInt("sent0",0),s1=p.getInt("sent1",0);int mode=p.getInt("mode",2);
   int sim=-1;if(mode==0&&s0<l0)sim=0;else if(mode==1&&s1<l1)sim=1;
   else if(mode==2){if(s0<l0&&(s1>=l1||s0<=s1))sim=0;else if(s1<l1)sim=1;}
   if(sim<0)break;
   String[] job=q.remove(0);boolean ok=sendOne(job[0],job[1],sim);
   p.edit().putInt("sent"+sim,p.getInt("sent"+sim,0)+1).apply();
   List<String[]> rep=rows("report");rep.add(0,new String[]{job[0],ok?"Safal":"Fail",job[1],new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date())});
   if(rep.size()>1000)rep=rep.subList(0,1000);saveRows("report",rep);saveRows("queue",q);
   try{Thread.sleep(Math.max(1,p.getInt("delay",7))*1000L);}catch(Exception e){}}
  running=false;}).start();}
 public class Bridge{
  @JavascriptInterface public String deviceCode2(){return deviceCode();}
  @JavascriptInterface public int licStatus(){return lic;}
  @JavascriptInterface public String licInfo(){String exp=p.getString("licExpiry","");
   long days=-1;try{java.util.Date e=new SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(exp);
    days=(e.getTime()-System.currentTimeMillis())/86400000L+1;}catch(Exception ex){}
   return "{\"status\":"+lic+",\"name\":\""+p.getString("licName","")+"\",\"expiry\":\""+exp+"\",\"days\":"+days+",\"gist\":"+(Config.GIST_ID.isEmpty()?0:1)+"}";}
  @JavascriptInterface public void recheck(){checkLicence();}
  @JavascriptInterface public void setMode(int m){p.edit().putInt("mode",m).apply();}
  @JavascriptInterface public String simList(){StringBuilder b=new StringBuilder("[");
   List<SubscriptionInfo> l=sims();
   for(int i=0;i<l.size();i++){SubscriptionInfo s=l.get(i);if(i>0)b.append(",");
    String nm="",num="",car="";
    try{nm=String.valueOf(s.getDisplayName());}catch(Exception e){}
    try{num=s.getNumber()==null?"":s.getNumber();}catch(Exception e){}
    try{car=String.valueOf(s.getCarrierName());}catch(Exception e){}
    b.append("{\"slot\":").append(s.getSimSlotIndex()+1)
     .append(",\"name\":\"").append(nm.replace("\"","")).append("\"")
     .append(",\"number\":\"").append(num.replace("\"","")).append("\"")
     .append(",\"carrier\":\"").append(car.replace("\"","")).append("\"}");}
   return b.append("]").toString();}
  @JavascriptInterface public String stats(){resetDay();List<String[]> rep=rows("report");int ok=0,f=0;
   for(String[] a:rep)if(a[1].equals("Safal"))ok++;else f++;
   int l0=Math.max(1,p.getInt("limit0",100)),l1=Math.max(1,p.getInt("limit1",100)),s0=p.getInt("sent0",0),s1=p.getInt("sent1",0);
   int ns=Math.max(1,Math.min(2,sims().size()));
   int[] wk=new int[7];String[] wl=new String[7];String[] dn={"Ravi","Som","Mang","Budh","Guru","Shukra","Shani"};
   Calendar cal=Calendar.getInstance();
   for(int i=6;i>=0;i--){Calendar c=(Calendar)cal.clone();c.add(Calendar.DAY_OF_YEAR,i-6);
    String ds=new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(c.getTime());
    wl[i]=i==6?"Aaj":dn[c.get(Calendar.DAY_OF_WEEK)-1];
    for(String[] a:rep)if(a.length>3&&a[3].equals(ds))wk[i]++;}
   StringBuilder wj=new StringBuilder(),lj=new StringBuilder();
   for(int i=0;i<7;i++){if(i>0){wj.append(",");lj.append(",");}
    wj.append(wk[i]);lj.append("\"").append(wl[i]).append("\"");}
   return "{\"limit\":"+(ns==1?l0:l0+l1)+",\"sims\":"+ns+",\"sent\":"+(s0+s1)+",\"s1\":"+s0+",\"s2\":"+s1+
    ",\"l1\":"+l0+",\"l2\":"+l1+",\"pending\":"+rows("queue").size()+",\"ok\":"+ok+",\"fail\":"+f+
    ",\"delay\":"+p.getInt("delay",7)+",\"mode\":"+p.getInt("mode",2)+",\"week\":["+wj+"],\"weekLabels\":["+lj+"]}";}
  @JavascriptInterface public String report(){List<String[]> rep=rows("report");int ok=0,f=0;StringBuilder h=new StringBuilder();
   for(String[] a:rep){if(a[1].equals("Safal"))ok++;else f++;}
   h.append("<b style='color:#159947'>Safal: ").append(ok).append("</b> &nbsp; <b style='color:#d33'>Fail: ")
    .append(f).append("</b> &nbsp; <b style='color:#f08a00'>Pending: ").append(rows("queue").size()).append("</b><hr>");
   int c=0;for(String[] a:rep){if(c++>100)break;
    h.append("<div style='padding:8px 0;border-bottom:1px solid #eee'>").append(a[0])
     .append(" <span style='float:right;color:").append(a[1].equals("Safal")?"#159947":"#d33")
     .append("'><b>").append(a[1]).append("</b></span></div>");}
   if(rep.isEmpty())h.append("<p style='color:#777'>Abhi koi SMS nahi gaya</p>");return h.toString();}
  @JavascriptInterface public void start(String nums,String msg,int mode){paused=false;
   if(checkSelfPermission(Manifest.permission.SEND_SMS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
    runOnUiThread(()->{Toast.makeText(MainActivity.this,"SMS permission Allow karo, fir Start dabao",Toast.LENGTH_LONG).show();
     requestPermissions(new String[]{Manifest.permission.SEND_SMS},2);});return;}
   List<String[]> q=rows("queue");for(String n:nums.split(","))if(n.trim().length()>=10)q.add(new String[]{n.trim(),msg.replace("|"," ")});
   saveRows("queue",q);p.edit().putInt("mode",mode).apply();runQueue();}
  @JavascriptInterface public void startQueue(){paused=false;runQueue();}
  @JavascriptInterface public void pauseQueue(){paused=true;}
  @JavascriptInterface public void resumeQueue(){paused=false;runQueue();}
  @JavascriptInterface public void stopQueue(){paused=false;saveRows("queue",new ArrayList<>());}
  @JavascriptInterface public void retryFail(){List<String[]> rep=rows("report"),q=rows("queue"),keep=new ArrayList<>();
   for(String[] a:rep)if(a[1].equals("Fail"))q.add(new String[]{a[0],a.length>2?a[2]:""});else keep.add(a);
   saveRows("report",keep);saveRows("queue",q);runQueue();}
  @JavascriptInterface public void saveSettings(int a,int b,int d){if(a<1)a=100;if(b<1)b=100;if(d<1)d=7;p.edit().putInt("limit0",a).putInt("limit1",b).putInt("delay",d).commit();}
  @JavascriptInterface public void saveTemplate(String t){p.edit().putString("template",t).apply();}
  @JavascriptInterface public String template(){return p.getString("template","");}
  @JavascriptInterface public void pickContacts(){runOnUiThread(()->{LinkedHashSet<String> set=new LinkedHashSet<>();
   try{Cursor c=getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
    new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},null,null,null);
    if(c!=null){while(c.moveToNext()){String n=c.getString(0).replaceAll("[^0-9]","");
     if(n.length()>10)n=n.substring(n.length()-10);if(n.length()==10)set.add(n);}c.close();}}catch(Exception e){}
   Toast.makeText(MainActivity.this,set.size()+" contact mile",Toast.LENGTH_SHORT).show();
   web.evaluateJavascript("addNumbers('"+String.join(",",set)+"')",null);});}
  @JavascriptInterface public void pickFile(){runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
   i.setType("*/*");startActivityForResult(i,7);});}
 }
 public void onBackPressed(){web.evaluateJavascript("handleBack()",v->{
   if(v==null||v.contains("false"))finish();});}
 protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);
  if(req==8&&res==RESULT_OK&&data!=null){try{Cursor c=getContentResolver().query(data.getData(),
   new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},null,null,null);
   if(c!=null&&c.moveToFirst()){String n=c.getString(0).replaceAll("[^0-9]","");
    if(n.length()>10)n=n.substring(n.length()-10);
    web.evaluateJavascript("addNumbers('"+n+"')",null);}if(c!=null)c.close();}catch(Exception e){}}
  if(req==7&&res==RESULT_OK&&data!=null){try{InputStream in=getContentResolver().openInputStream(data.getData());
   ByteArrayOutputStream o=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
   while((n=in.read(buf))>0)o.write(buf,0,n);
   LinkedHashSet<String> set=new LinkedHashSet<>();
   java.util.regex.Matcher m=java.util.regex.Pattern.compile("[6-9]\\d{9}").matcher(o.toString());
   while(m.find())set.add(m.group());
   web.evaluateJavascript("addNumbers('"+String.join(",",set)+"')",null);
   Toast.makeText(this,set.size()+" number mile",Toast.LENGTH_SHORT).show();}catch(Exception e){}}}
}