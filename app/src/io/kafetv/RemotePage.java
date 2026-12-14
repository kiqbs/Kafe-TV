package io.kafetv;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The page a phone opens from the QR code in Settings > Configure on phone, to set up the home screen without the
 * remote: the shelf (add, remove, reorder), the city, the theme, the temperature unit, the weather and calendar cards,
 * and the photos ({@link PhotoPage} answers under /photos). Same rules as {@link PhotoPage}: LAN only, a random token
 * in the address, it closes after 10 minutes of inactivity or when the screen is left. Secrets (the TMDB key, Plex)
 * are never read or written here.
 */
final class RemotePage {
    /** Called on the page's own threads, never the UI's. */
    interface Listener {
        void changed();
        void photosChanged();
        void photosReceiving();
        void closed(RemotePage page, boolean expired);
    }

    static final long OPEN_FOR = 10 * 60_000L;
    private static final int MAX_REQUESTS = 4000, MAX_ANSWERING = 6;
    private static final long HEAD_DEADLINE_NS = 15_000_000_000L;

    final String url;
    private final Context app;
    private final String path;
    private final Listener listener;
    private final LanServer server;
    private volatile PhotoPage photos;

    RemotePage(Context context, InetAddress lan, Listener listener) throws IOException {
        this.app = context.getApplicationContext();
        this.listener = listener;
        server = new LanServer("RemotePage", lan, 8, OPEN_FOR, MAX_REQUESTS, MAX_ANSWERING, 15_000, new LanServer.Handler() {
            @Override public boolean handle(InputStream in, OutputStream out) throws IOException {
                RemotePage.this.handle(in, out);
                return false;
            }
            @Override public void closed(boolean expired) {
                listener.closed(RemotePage.this, expired);
            }
        });
        path = server.path;
        url = server.url;
        photos = new PhotoPage(app, new PhotoPage.Listener() {
            @Override public void receiving() { listener.photosReceiving(); }
            @Override public void changed() { listener.photosChanged(); }
            @Override public void closed(PhotoPage page, boolean expired) { }
        }, server, path + "/photos", path, Ui.tr("Configure on phone"));
    }

    void close() {
        server.close();
    }

    private void handle(InputStream in, OutputStream out) throws IOException {
        String head = LanServer.readHead(in, System.nanoTime() + HEAD_DEADLINE_NS);
        if (head == null) return;
        int crlf = head.indexOf("\r\n");
        String[] line = head.substring(0, Math.max(0, crlf)).split(" ");
        String method = line.length > 1 ? line[0] : "", rawTarget = line.length > 1 ? line[1] : "";
        String target = rawTarget, query = "";
        int q = rawTarget.indexOf('?');
        if (q >= 0) {
            target = rawTarget.substring(0, q);
            query = rawTarget.substring(q + 1);
        }
        if (!target.equals(path) && !target.startsWith(path + "/")) {
            text(out, "404 Not Found", "Not found");
            return;
        }
        server.touch();
        String sub = target.substring(path.length());
        if (sub.equals("/photos") || sub.startsWith("/photos/")) {
            PhotoPage p = photos;
            if (p == null) text(out, "503 Service Unavailable", "Not ready");
            else p.route(method, sub.substring("/photos".length()), query, in, out, head);
            return;
        }
        boolean get = method.equals("GET") || method.equals("HEAD"), post = method.equals("POST");
        if (sub.isEmpty() || sub.equals("/")) {
            if (get) LanServer.respond(out, "200 OK", "text/html; charset=utf-8", method.equals("HEAD") ? new byte[0] : page());
            else text(out, "405 Method Not Allowed", "");
            return;
        }
        if (sub.equals("/state") && get) {
            LanServer.respondJson(out, "200 OK", stateJson());
            return;
        }
        if (sub.equals("/city/search") && get) {
            citySearch(out, LanServer.queryParam(query, "q"));
            return;
        }
        if (!post) {
            text(out, "404 Not Found", "Not found");
            return;
        }
        if (server.isClosed()) {
            LanServer.respondJson(out, "409 Conflict", errorJson(Ui.tr("This code has expired.")));
            return;
        }
        switch (sub) {
            case "/set": setOption(out, LanServer.queryParam(query, "key"), LanServer.queryParam(query, "value")); return;
            case "/shelf": setShelf(out, LanServer.queryParam(query, "order")); return;
            case "/city/set": setCity(out, query); return;
            default: text(out, "404 Not Found", "Not found");
        }
    }

    private static void text(OutputStream out, String status, String body) throws IOException {
        LanServer.respond(out, status, "text/plain; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    // MARK: - Settings

    private void setOption(OutputStream out, String key, String value) throws IOException {
        boolean ok = true;
        switch (key) {
            case "theme":
                if (value.equals("auto") || value.equals("light") || value.equals("dark")) Prefs.setTheme(value); else ok = false;
                break;
            case "temperature":
                if (value.equals("auto") || value.equals("C") || value.equals("F")) Prefs.setTemperature(value); else ok = false;
                break;
            case "forecast":
                if (value.equals("hours") || value.equals("days")) Prefs.setForecast(value); else ok = false;
                break;
            case "weather":
                if (value.equals("on") || value.equals("off")) Prefs.setWeather(value.equals("on")); else ok = false;
                break;
            case "calendar":
                if (value.equals("on") || value.equals("off")) Prefs.setCalendar(value.equals("on")); else ok = false;
                break;
            case "largeText":
                if (value.equals("on") || value.equals("off")) Prefs.setLargeText(value.equals("on")); else ok = false;
                break;
            case "reduceTransparency":
                if (value.equals("on") || value.equals("off")) Prefs.setReduceTransparency(value.equals("on")); else ok = false;
                break;
            case "highContrastFocus":
                if (value.equals("on") || value.equals("off")) Prefs.setHighContrastFocus(value.equals("on")); else ok = false;
                break;
            case "reduceMotion":
                if (value.equals("on") || value.equals("off")) Prefs.setReduceMotion(value.equals("on")); else ok = false;
                break;
            default:
                ok = false;
        }
        if (!ok) {
            LanServer.respondJson(out, "400 Bad Request", errorJson(Ui.tr("Could not reach the TV.")));
            return;
        }
        applied();
        LanServer.respondJson(out, "200 OK", stateJson());
    }

    private void setShelf(OutputStream out, String order) throws IOException {
        PackageManager pm = app.getPackageManager();
        Set<String> allowed = new HashSet<>();
        for (String[] cand : HomeApps.shelfCandidates(app)) allowed.add(cand[0]);
        List<String> next = new ArrayList<>();
        for (String pkg : order.split(",")) {
            if (pkg.isEmpty() || next.contains(pkg) || !allowed.contains(pkg) || HomeApps.launchIntent(pm, pkg) == null) continue;
            next.add(pkg);
        }
        if (next.size() > HomeApps.maxShelf(app)) {
            LanServer.respondJson(out, "400 Bad Request", errorJson(Ui.tr("The shelf is full. Make room in Home Settings › Shelf.")));
            return;
        }
        Prefs.setShelf(next);
        applied();
        LanServer.respondJson(out, "200 OK", stateJson());
    }

    private void setCity(OutputStream out, String query) throws IOException {
        String name = LanServer.queryParam(query, "name").trim(), cc = LanServer.queryParam(query, "cc").trim();
        double lat, lon;
        try {
            lat = Double.parseDouble(LanServer.queryParam(query, "lat"));
            lon = Double.parseDouble(LanServer.queryParam(query, "lon"));
        } catch (NumberFormatException e) {
            lat = lon = Double.NaN;
        }
        if (name.isEmpty() || name.length() > 80 || cc.length() > 3 || !(Math.abs(lat) <= 90) || !(Math.abs(lon) <= 180)) {
            LanServer.respondJson(out, "400 Bad Request", errorJson(Ui.tr("No city with that name.")));
            return;
        }
        Prefs.setCity(name, String.format(Locale.US, "%.4f", lat), String.format(Locale.US, "%.4f", lon), cc);
        applied();
        LanServer.respondJson(out, "200 OK", stateJson());
    }

    private void citySearch(OutputStream out, String q) throws IOException {
        JSONArray arr = new JSONArray();
        try {
            if (q.trim().length() >= 2 && q.length() <= 80) {
                for (String[] c : HomeData.findCity(q)) {
                    JSONObject o = new JSONObject();
                    o.put("label", c[0]).put("city", c[1]).put("lat", c[2]).put("lon", c[3]).put("cc", c.length > 4 ? c[4] : "");
                    arr.put(o);
                }
            }
            LanServer.respondJson(out, "200 OK", new JSONObject().put("results", arr).toString());
        } catch (Exception e) {
            LanServer.respondJson(out, "502 Bad Gateway", errorJson(Ui.trf("Couldn't search now: {error}", "error", String.valueOf(e.getMessage()))));
        }
    }

    private void applied() {
        try {
            HomeData.get(app).settingsChanged();
        } catch (RuntimeException e) {
            AppLog.w("remote page: " + e.getMessage());
        }
        listener.changed();
    }

    // MARK: - State

    private String stateJson() {
        PackageManager pm = app.getPackageManager();
        Map<String, String> labels = new LinkedHashMap<>();
        for (String[] cand : HomeApps.shelfCandidates(app)) labels.put(cand[0], cand[1]);
        JSONObject o = new JSONObject();
        try {
            JSONArray shelf = new JSONArray();
            Set<String> onShelf = new HashSet<>();
            for (String pkg : HomeApps.shelfPackages(app)) {
                if (HomeApps.launchIntent(pm, pkg) == null || !onShelf.add(pkg)) continue;
                String label = labels.get(pkg);
                shelf.put(new JSONObject().put("pkg", pkg).put("label", label != null ? label : pkg));
            }
            JSONArray more = new JSONArray();
            for (Map.Entry<String, String> e : labels.entrySet()) {
                if (!onShelf.contains(e.getKey())) more.put(new JSONObject().put("pkg", e.getKey()).put("label", e.getValue()));
            }
            int max = HomeApps.maxShelf(app);
            o.put("ok", true);
            o.put("shelf", shelf).put("more", more).put("max", max == Integer.MAX_VALUE ? 0 : max);
            o.put("city", Prefs.city()).put("theme", Prefs.theme()).put("temperature", Prefs.temperature());
            o.put("forecast", Prefs.forecast()).put("weather", Prefs.weather()).put("calendar", Prefs.calendar());
            o.put("largeText", Prefs.largeText()).put("reduceTransparency", Prefs.reduceTransparency())
                    .put("highContrastFocus", Prefs.highContrastFocus()).put("reduceMotion", Prefs.reduceMotion());
        } catch (JSONException ignored) {
        }
        return o.toString();
    }

    private static String errorJson(String error) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false).put("error", error);
        } catch (JSONException ignored) {
        }
        return o.toString();
    }

    // MARK: - The phone page (in the TV's language)

    private byte[] page() {
        Map<String, String> t = new HashMap<>();
        StringBuilder b = new StringBuilder(8192);
        b.append("<!doctype html><html lang=\"").append(LanServer.esc(Ui.language))
                .append("\"><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(LanServer.esc(Ui.tr("Configure on phone"))).append(" · Kafe TV</title><style>")
                .append("*{box-sizing:border-box}body{margin:0 auto;max-width:42em;padding:20px 20px 60px;font:16px/1.45 system-ui,-apple-system,sans-serif;background:#1c1c1e;color:#f5f5f7}")
                .append("h1{font-size:23px;margin:0 0 4px}h2{font-size:13px;letter-spacing:.06em;text-transform:uppercase;color:#98989d;margin:26px 0 8px;font-weight:600}")
                .append(".sub{color:#98989d;font-size:14px;margin:0 0 6px}")
                .append(".card{background:#2c2c2e;border-radius:14px;overflow:hidden}")
                .append(".row{display:flex;align-items:center;gap:10px;padding:12px 14px;border-top:1px solid #3a3a3c;min-height:52px}.row:first-child{border-top:0}")
                .append(".row .n{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
                .append("button{font:600 15px system-ui,sans-serif;border:0;border-radius:10px;padding:9px 13px;background:#3a3a3c;color:#f5f5f7;cursor:pointer}")
                .append("button:disabled{opacity:.35}button.pri{background:#f5f5f7;color:#1c1c1e}button.no{color:#ff8a80}")
                .append(".ic{width:38px;padding:9px 0;text-align:center}.seg{display:flex;gap:6px;padding:12px 14px;flex-wrap:wrap}")
                .append(".seg button{flex:1;min-width:5em}.seg button.on{background:#f5f5f7;color:#1c1c1e}")
                .append(".lab{padding:12px 14px 0;color:#98989d;font-size:14px}")
                .append("input[type=search]{flex:1;min-width:0;font:16px system-ui,sans-serif;padding:11px 12px;border-radius:10px;border:0;background:#3a3a3c;color:#f5f5f7}")
                .append("a.go{display:block;padding:14px;text-decoration:none;color:#f5f5f7;font-weight:600}")
                .append(".msg{position:fixed;left:50%;bottom:18px;transform:translateX(-50%);background:#f5f5f7;color:#1c1c1e;padding:10px 18px;border-radius:20px;font-weight:600;opacity:0;transition:opacity .2s;pointer-events:none}")
                .append(".msg.show{opacity:1}.msg.err{background:#ffc266}.cur{color:#98989d;font-size:14px;padding:12px 14px}")
                .append("</style>");
        b.append("<h1>").append(LanServer.esc(Ui.tr("Configure on phone"))).append("</h1>");
        b.append("<p class=sub>").append(LanServer.esc(Ui.tr("Change the shelf, city, theme and photos from your phone, without the remote."))).append("</p>");
        section(b, Ui.tr("Shelf"), "<div class=card id=shelf></div><div class=card id=more style=\"margin-top:10px\"></div>");
        section(b, Ui.tr("City"), "<div class=card><div class=cur id=cur></div><div class=row><input id=q type=search enterkeyhint=search autocomplete=off placeholder=\""
                + LanServer.esc(Ui.tr("Type the city's name")) + "\"><button class=pri id=go>" + LanServer.esc(Ui.tr("Search")) + "</button></div><div id=res></div></div>");
        section(b, Ui.tr("Theme"), "<div class=card><div class=seg id=theme></div></div>");
        section(b, Ui.tr("Temperature"), "<div class=card><div class=seg id=temperature></div></div>");
        section(b, Ui.tr("Weather"), "<div class=card><div class=seg id=weather></div><div class=lab>" + LanServer.esc(Ui.tr("Forecast"))
                + "</div><div class=seg id=forecast></div></div>");
        section(b, Ui.tr("Calendar"), "<div class=card><div class=seg id=calendar></div></div>");
        section(b, Ui.tr("Accessibility"), "<div class=card>"
                + "<div class=lab>" + LanServer.esc(Ui.tr("Large text")) + "</div><div class=seg id=largeText></div>"
                + "<div class=lab>" + LanServer.esc(Ui.tr("Reduce transparency")) + "</div><div class=seg id=reduceTransparency></div>"
                + "<div class=lab>" + LanServer.esc(Ui.tr("High-contrast focus")) + "</div><div class=seg id=highContrastFocus></div>"
                + "<div class=lab>" + LanServer.esc(Ui.tr("Reduce motion")) + "</div><div class=seg id=reduceMotion></div>"
                + "</div>");
        section(b, Ui.tr("My Photos"), "<div class=card><a class=go href=\"" + LanServer.esc(path) + "/photos\">" + LanServer.esc(Ui.tr("My Photos")) + " ›</a></div>");
        b.append("<div id=msg class=msg></div><script>");
        b.append("var BASE=").append(jsStr(path)).append(";var MAX=0,ST=null;");
        b.append("var T={on:").append(jsStr(Ui.tr("On"))).append(",off:").append(jsStr(Ui.tr("Off")))
                .append(",auto:").append(jsStr(Ui.tr("Automatic"))).append(",light:").append(jsStr(Ui.tr("Light")))
                .append(",dark:").append(jsStr(Ui.tr("Dark"))).append(",hours:").append(jsStr(Ui.tr("Next hours")))
                .append(",days:").append(jsStr(Ui.tr("Next days"))).append(",add:").append(jsStr(Ui.tr("Add to shelf")))
                .append(",rm:").append(jsStr(Ui.tr("Remove from shelf"))).append(",mv:").append(jsStr(Ui.tr("Move")))
                .append(",saved:").append(jsStr(Ui.tr("Saved"))).append(",none:").append(jsStr(Ui.tr("No city with that name.")))
                .append(",searching:").append(jsStr(Ui.tr("Searching…"))).append(",full:").append(jsStr(Ui.tr("The shelf is full. Make room in Home Settings › Shelf.")))
                .append(",err:").append(jsStr(Ui.tr("Could not reach the TV."))).append(",expired:").append(jsStr(Ui.tr("This code has expired."))).append("};");
        b.append("var $=function(i){return document.getElementById(i)},mt=0;");
        b.append("function say(t,e){var m=$('msg');m.textContent=t;m.className='msg show'+(e?' err':'');clearTimeout(mt);mt=setTimeout(function(){m.className='msg'},2200);}");
        b.append("function call(path,post){return fetch(BASE+path,{method:post?'POST':'GET'}).then(function(r){return r.json().then(function(d){if(r.status===409)throw new Error(T.expired);if(!d.ok&&d.error)throw new Error(d.error);return d;});});}");
        b.append("function btn(txt,fn,cls,dis,label){var b=document.createElement('button');b.textContent=txt;if(cls)b.className=cls;if(label)b.setAttribute('aria-label',label);b.disabled=!!dis;b.onclick=fn;return b;}");
        b.append("function row(name,btns){var r=document.createElement('div');r.className='row';var n=document.createElement('span');n.className='n';n.textContent=name;r.appendChild(n);btns.forEach(function(x){r.appendChild(x)});return r;}");
        b.append("function saveShelf(list){call('/shelf?order='+encodeURIComponent(list.join(',')),true).then(function(d){render(d);say(T.saved)}).catch(function(e){say(e.message||T.err,1)});}");
        b.append("function render(d){ST=d;MAX=d.max;");
        b.append("var sh=$('shelf'),mo=$('more');sh.innerHTML='';mo.innerHTML='';var order=d.shelf.map(function(a){return a.pkg});");
        b.append("d.shelf.forEach(function(a,i){sh.appendChild(row(a.label,[");
        b.append("btn('↑',function(){var o=order.slice();o.splice(i-1,0,o.splice(i,1)[0]);saveShelf(o)},'ic',i==0,T.mv),");
        b.append("btn('↓',function(){var o=order.slice();o.splice(i+1,0,o.splice(i,1)[0]);saveShelf(o)},'ic',i==order.length-1,T.mv),");
        b.append("btn('×',function(){saveShelf(order.filter(function(p){return p!=a.pkg}))},'ic no',false,T.rm)]));});");
        b.append("var full=MAX&&order.length>=MAX;");
        b.append("d.more.forEach(function(a){mo.appendChild(row(a.label,[btn('+',function(){if(full){say(T.full,1);return}saveShelf(order.concat([a.pkg]))},'ic',false,T.add)]));});");
        b.append("mo.style.display=d.more.length?'block':'none';");
        b.append("$('cur').textContent=d.city;");
        b.append("seg('theme',[['auto',T.auto],['light',T.light],['dark',T.dark]],d.theme);");
        b.append("seg('temperature',[['auto',T.auto],['C','°C'],['F','°F']],d.temperature);");
        b.append("seg('weather',[['on',T.on],['off',T.off]],d.weather?'on':'off');");
        b.append("seg('forecast',[['hours',T.hours],['days',T.days]],d.forecast);");
        b.append("seg('calendar',[['on',T.on],['off',T.off]],d.calendar?'on':'off');");
        b.append("seg('largeText',[['on',T.on],['off',T.off]],d.largeText?'on':'off');");
        b.append("seg('reduceTransparency',[['on',T.on],['off',T.off]],d.reduceTransparency?'on':'off');");
        b.append("seg('highContrastFocus',[['on',T.on],['off',T.off]],d.highContrastFocus?'on':'off');");
        b.append("seg('reduceMotion',[['on',T.on],['off',T.off]],d.reduceMotion?'on':'off');}");
        b.append("function seg(key,opts,now){var el=$(key);el.innerHTML='';opts.forEach(function(o){var b=btn(o[1],function(){call('/set?key='+key+'&value='+encodeURIComponent(o[0]),true).then(function(d){render(d);say(T.saved)}).catch(function(e){say(e.message||T.err,1)})},o[0]==now?'on':'');el.appendChild(b);});}");
        b.append("function search(){var q=$('q').value.trim();if(q.length<2)return;var res=$('res');res.innerHTML='';res.appendChild(row(T.searching,[]));");
        b.append("call('/city/search?q='+encodeURIComponent(q)).then(function(d){res.innerHTML='';if(!d.results.length){res.appendChild(row(T.none,[]));return}");
        b.append("d.results.forEach(function(c){var r=row(c.label,[btn('✓',function(){call('/city/set?name='+encodeURIComponent(c.city)+'&lat='+c.lat+'&lon='+c.lon+'&cc='+encodeURIComponent(c.cc),true).then(function(d){res.innerHTML='';$('q').value='';render(d);say(T.saved)}).catch(function(e){say(e.message||T.err,1)})},'ic',false,T.saved)]);res.appendChild(r);});})");
        b.append(".catch(function(e){res.innerHTML='';say(e.message||T.err,1)});}");
        b.append("$('go').onclick=search;$('q').onkeydown=function(e){if(e.key==='Enter')search()};");
        b.append("call('/state').then(render).catch(function(e){say(e.message||T.expired,1)});");
        b.append("</script></html>");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void section(StringBuilder b, String title, String html) {
        b.append("<h2>").append(LanServer.esc(title)).append("</h2>").append(html);
    }

    private static String jsStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder out = new StringBuilder(s.length() + 2);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') out.append("\\\\");
            else if (c == '"') out.append("\\\"");
            else if (c == '\n') out.append("\\n");
            else if (c == '\r') out.append("\\r");
            else if (c == '<') out.append("\\u003c");
            else out.append(c);
        }
        out.append('"');
        return out.toString();
    }
}
