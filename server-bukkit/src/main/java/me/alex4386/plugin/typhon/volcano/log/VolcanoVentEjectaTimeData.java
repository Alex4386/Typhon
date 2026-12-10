package me.alex4386.plugin.typhon.volcano.log;

import me.alex4386.plugin.typhon.TyphonUtils;
import org.json.simple.JSONObject;

public class VolcanoVentEjectaTimeData {
    public long startTime;
    public long endTime;
    public long endOfLavaFlowTime = -1;

    public int ejectaVolume;

    // Snapshot metadata captured at eruption end
    public int summitX = Integer.MIN_VALUE;
    public int summitY = Integer.MIN_VALUE;
    public int summitZ = Integer.MIN_VALUE;
    public int baseY = Integer.MIN_VALUE;
    public double silicateLevel = -1;
    public double gasContent = -1;
    public String eruptionStyle = null;
    public String ventType = null;
    public int craterRadius = -1;
    public double longestFlowLength = -1;
    public double longestNormalLavaFlowLength = -1;
    public double currentFlowLength = -1;
    public double currentNormalLavaFlowLength = -1;
    public long startTick = -1;
    public long endTick = -1;
    public long endOfLavaFlowTick = -1;

    public VolcanoVentEjectaTimeData(long startTime, long endTime, int ejectaVolume) {
        this.startTime = startTime;
        this.endTime = endTime;
        this.ejectaVolume = ejectaVolume;
    }

    public VolcanoVentEjectaTimeData(JSONObject jsonObject) {
        this.load(jsonObject);
    }

    public boolean hasMetadata() {
        return summitY != Integer.MIN_VALUE;
    }

    /** Every key is required; only the {@code metadata} object as a whole is absent for an eruption that recorded none. */
    public void load(JSONObject jsonObject) {
        JSONObject timeData = (JSONObject) TyphonUtils.need(jsonObject, "time");
        this.startTime = (long) TyphonUtils.need(timeData, "start");
        this.endTime = (long) TyphonUtils.need(timeData, "end");
        this.endOfLavaFlowTime = (long) TyphonUtils.need(timeData, "endOfLavaFlow");
        this.startTick = (long) TyphonUtils.need(timeData, "startTick");
        this.endTick = (long) TyphonUtils.need(timeData, "endTick");
        this.endOfLavaFlowTick = (long) TyphonUtils.need(timeData, "endOfLavaFlowTick");

        this.ejectaVolume = (int) (long) TyphonUtils.need(jsonObject, "volume");

        JSONObject meta = (JSONObject) jsonObject.get("metadata");
        if (meta != null) {
            JSONObject summit = (JSONObject) TyphonUtils.need(meta, "summit");
            this.summitX = (int) (long) TyphonUtils.need(summit, "x");
            this.summitY = (int) (long) TyphonUtils.need(summit, "y");
            this.summitZ = (int) (long) TyphonUtils.need(summit, "z");
            this.baseY = (int) (long) TyphonUtils.need(meta, "baseY");
            this.silicateLevel = (double) TyphonUtils.need(meta, "silicateLevel");
            this.gasContent = (double) TyphonUtils.need(meta, "gasContent");
            this.eruptionStyle = (String) meta.get("eruptionStyle");
            this.ventType = (String) meta.get("ventType");
            this.craterRadius = (int) (long) TyphonUtils.need(meta, "craterRadius");
            this.longestFlowLength = (double) TyphonUtils.need(meta, "longestFlowLength");
            this.longestNormalLavaFlowLength = (double) TyphonUtils.need(meta, "longestNormalLavaFlowLength");
            this.currentFlowLength = (double) TyphonUtils.need(meta, "currentFlowLength");
            this.currentNormalLavaFlowLength = (double) TyphonUtils.need(meta, "currentNormalLavaFlowLength");
        }
    }

    @SuppressWarnings("unchecked")
    public JSONObject serialize() {
        JSONObject jsonObject = new JSONObject();

        JSONObject timeData = new JSONObject();
        timeData.put("start", startTime);
        timeData.put("end", endTime);
        timeData.put("endOfLavaFlow", endOfLavaFlowTime > 0 ? endOfLavaFlowTime : endTime);
        // -1: not known (the eruption is still running, or was recorded without server ticks)
        timeData.put("startTick", startTick);
        timeData.put("endTick", endTick);
        timeData.put("endOfLavaFlowTick", endOfLavaFlowTick >= 0 ? endOfLavaFlowTick : endTick);

        jsonObject.put("time", timeData);
        jsonObject.put("volume", ejectaVolume);

        // Serialize metadata if present
        if (hasMetadata()) {
            JSONObject meta = new JSONObject();
            JSONObject summit = new JSONObject();
            summit.put("x", summitX);
            summit.put("y", summitY);
            summit.put("z", summitZ);
            meta.put("summit", summit);
            meta.put("baseY", baseY);
            meta.put("silicateLevel", silicateLevel);
            meta.put("gasContent", gasContent);
            meta.put("eruptionStyle", eruptionStyle);
            meta.put("ventType", ventType);
            meta.put("craterRadius", craterRadius);
            meta.put("longestFlowLength", longestFlowLength);
            meta.put("longestNormalLavaFlowLength", longestNormalLavaFlowLength);
            meta.put("currentFlowLength", currentFlowLength);
            meta.put("currentNormalLavaFlowLength", currentNormalLavaFlowLength);
            jsonObject.put("metadata", meta);
        }

        return jsonObject;
    }
}
