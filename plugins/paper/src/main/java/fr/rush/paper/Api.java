package fr.rush.paper;

import com.google.gson.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.Consumer;

final class Api implements AutoCloseable {
    private final RushPlugin plugin;
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    Api(RushPlugin plugin) { this.plugin=plugin; }

    private static final class Response {
        final int status; final JsonObject body;
        Response(int status,JsonObject body) { this.status=status; this.body=body; }
    }

    private Response request(String path,JsonObject data,int timeoutMillis) throws IOException {
        HttpURLConnection connection=(HttpURLConnection)new URL(plugin.config.get("api").getAsString()+path).openConnection();
        try {
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(timeoutMillis);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization","Bearer "+plugin.config.get("token").getAsString());
            connection.setRequestProperty("Content-Type","application/json");
            byte[] body=data.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try(OutputStream out=connection.getOutputStream()) { out.write(body); }
            int status=connection.getResponseCode();
            InputStream stream=status>=400?connection.getErrorStream():connection.getInputStream();
            if(stream==null)return new Response(status,new JsonObject());
            try(Reader reader=new InputStreamReader(stream,StandardCharsets.UTF_8)) {
                JsonElement parsed=new JsonParser().parse(reader);
                return new Response(status,parsed.isJsonObject()?parsed.getAsJsonObject():new JsonObject());
            }
        } finally { connection.disconnect(); }
    }

    void post(String path, JsonObject data, Consumer<JsonObject> success, Consumer<String> error) {
        executor.submit(()-> {
            try {
                Response response=request(path,data,8000);
                JsonObject result=response.body;
                if(response.status!=200) throw new IllegalStateException(result.has("error")?result.get("error").getAsString():"API indisponible");
                if(plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin,()->success.accept(result));
            } catch(Exception ex) {
                if(plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin,()->error.accept(ex.getMessage()));
            }
        });
    }
    /** Blocking call: only from Paper's async threads (pre-login), never from the main thread. */
    JsonObject postSync(String path,JsonObject data) throws Exception {
        Response response=request(path,data,4000);
        if(response.status!=200) throw new IllegalStateException("API "+response.status);
        return response.body;
    }
    void command(Player player,String action,String[] args,Consumer<JsonObject> consumer) {
        query(player,action,args,consumer,message->Text.error(player,message));
    }
    /** Same as command, with the caller deciding how to show a refusal (menus fall back to another view). */
    void query(Player player,String action,String[] args,Consumer<JsonObject> consumer,Consumer<String> failure) {
        JsonObject body=new JsonObject(); body.addProperty("player",player.getUniqueId().toString()); body.addProperty("name",player.getName());
        body.addProperty("action",action); body.add("args",new Gson().toJsonTree(args));
        post("/command",body,result->{if(player.isOnline()) consumer.accept(result);},message->{if(player.isOnline()) failure.accept(message);});
    }
    public void close() { executor.shutdownNow(); }
}
