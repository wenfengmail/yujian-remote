package app.remote.assist;

import okhttp3.*;
import org.json.*;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** System DNS first. Only the configured development service has an HTTPS DNS fallback. */
final class ServiceDns implements Dns {
    private final OkHttpClient resolver = new OkHttpClient.Builder().dns(Dns.SYSTEM).connectTimeout(8,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS).build();
    @Override public List<InetAddress> lookup(String host) throws UnknownHostException {
        try { List<InetAddress> addresses=new ArrayList<>(Dns.SYSTEM.lookup(host));if(host.equals("remote.wanwan.ccwu.cc"))addresses.sort(Comparator.comparingInt(a -> a instanceof Inet4Address?0:1));return addresses; }
        catch (UnknownHostException original) {
            if (!host.equals("remote.wanwan.ccwu.cc")) throw original;
            try {
                Request request = new Request.Builder().url("https://dns.google/resolve?name="+host+"&type=A").build();
                try (Response response = resolver.newCall(request).execute()) {
                    if (!response.isSuccessful() || response.body()==null) throw original;
                    JSONObject o = new JSONObject(response.body().string()); JSONArray answers=o.optJSONArray("Answer");
                    List<InetAddress> result=new ArrayList<>();
                    if(answers!=null)for(int i=0;i<answers.length();i++){
                        JSONObject a=answers.optJSONObject(i);if(a==null||a.optInt("type")!=1)continue;
                        String ip=a.optString("data"); if(ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))result.add(InetAddress.getByAddress(host,InetAddress.getByName(ip).getAddress()));
                    }
                    if(result.isEmpty())throw original;
                    return result;
                }
            }catch(Exception e){throw original;}
        }
    }
}
