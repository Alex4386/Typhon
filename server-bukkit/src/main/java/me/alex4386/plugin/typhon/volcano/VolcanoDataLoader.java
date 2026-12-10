package me.alex4386.plugin.typhon.volcano;

import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.TyphonWorlds;

import org.json.simple.JSONObject;
import org.json.simple.parser.ParseException;

import java.io.File;
import java.io.IOException;
import java.nio.file.NotDirectoryException;
import java.util.HashMap;
import java.util.Map;

/**
 * The plugin's own files of a volcano, in the folder {@code paper} of the volcano's folder in its
 * world's store: {@code core.json}, {@code mainVent.json} and {@code vents/<name>.json}.
 */
public class VolcanoDataLoader {
    public Volcano volcano;

    public static String coreFilename = "core.json";
    public static String mainVentFilename = "mainVent.json";

    public static String ventsDirname = "vents";

    VolcanoDataLoader(Volcano volcano) {
        this.volcano = volcano;
    }

    public File getFile(String filename) {
        return new File(this.volcano.basePath.toString(), filename);
    }

    public JSONObject getCoreConfig() throws IOException, ParseException {
        File file = this.getFile(coreFilename);
        return TyphonUtils.parseJSON(file);
    }

    public JSONObject getMainVentConfig() throws IOException, ParseException {
        File file = this.getFile(mainVentFilename);
        return TyphonUtils.parseJSON(file);
    }

    /** The files of a folder; none where it does not exist (a volcano without sub vents has no vents folder). */
    public File[] getDirectoryFiles(String dirname) throws IOException {
        File dir = this.getFile(dirname);
        if (!dir.exists()) return new File[0];
        if (!dir.isDirectory())
            throw new NotDirectoryException(dir.getAbsolutePath() + " is not a directory!");

        File[] files = dir.listFiles();
        if (files == null) throw new IOException(dir.getAbsolutePath() + " cannot be listed");
        return files;
    }

    public Map<String, JSONObject> getJSONsFromDirectoryToMap(String dirname)
            throws IOException, ParseException {
        Map<String, JSONObject> map = new HashMap<>();

        for (File file : getDirectoryFiles(dirname)) {
            String fileName = file.getName();
            if (fileName.toLowerCase().endsWith(".json")) {
                int idx = fileName.lastIndexOf(".");
                String ventName = fileName.substring(0, idx);

                JSONObject ventConfig = TyphonUtils.parseJSON(file);
                map.put(ventName, ventConfig);
            }
        }

        return map;
    }

    /** Queued behind the writes of the same store, so that a write asked for earlier cannot bring the file back. */
    public void deleteJSONFromDirectory(String dirname, String filename) {
        String relative = dirname + "/" + filename + ".json";
        written.remove(relative);
        if (volcano.basePath != null) TyphonWorlds.io().delete(volcano.basePath.resolve(relative));
    }

    public Map<String, JSONObject> getSubVentConfigs() throws IOException, ParseException {
        return this.getJSONsFromDirectoryToMap(ventsDirname);
    }

    public void deleteSubVentConfig(String string) {
        this.deleteJSONFromDirectory(ventsDirname, string);
    }

    public void setCoreConfig(JSONObject jsonObject) {
        put(coreFilename, jsonObject);
    }

    public void setMainVentConfig(JSONObject jsonObject) {
        put(mainVentFilename, jsonObject);
    }

    public void setSubVentConfig(String name, JSONObject jsonObject) {
        put(ventsDirname + "/" + name + ".json", jsonObject);
    }

    /** What each file (by its path in the volcano's folder) was last handed to the store as. */
    private final Map<String, String> written = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Hands a file to the world's store, which writes it as the core's own files: on the writer
     * thread, as a temporary file that is forced to disk and renamed over the old one, so a crash
     * leaves the old file or the new one and never half of one. A file that has not changed since it
     * was last handed over is not written again; one whose write failed is.
     */
    private void put(String relative, JSONObject json) {
        if (volcano.basePath == null) return;
        String text = json.toJSONString();
        if (text.equals(written.put(relative, text))) return;
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        TyphonWorlds.io().write(volcano.basePath.resolve(relative), () -> bytes, () -> written.remove(relative, text));
    }
}
