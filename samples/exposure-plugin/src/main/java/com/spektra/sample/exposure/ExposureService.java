package com.spektra.sample.exposure;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import org.json.JSONObject;

/** Stateless calculation: no storage, camera or network permission. */
public final class ExposureService extends Service {
    private final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), request -> {
        if (request.what != 1 || request.replyTo == null || request.getData().getInt("api") != 1) return false;
        JSONObject response = new JSONObject();
        try {
            if (!"shutter".equals(request.getData().getString("tool"))) throw new IllegalArgumentException();
            JSONObject args = new JSONObject(request.getData().getString("json"));
            double aperture = args.getDouble("aperture"), iso = args.getDouble("iso"), ev = args.getDouble("ev100");
            if (!(aperture >= 0.7 && aperture <= 128 && iso >= 1 && iso <= 1_000_000 && ev >= -20 && ev <= 30)) {
                response.put("error", "请检查光圈（0.7–128）、ISO（1–1000000）和 EV100（−20–30）。");
            } else {
                double seconds = aperture * aperture * 100.0 / (iso * Math.pow(2.0, ev));
                response.put("result", new JSONObject().put("shutter_seconds", seconds)
                        .put("aperture", aperture).put("iso", iso).put("ev100", ev));
            }
        } catch (Exception malformed) {
            response = new JSONObject();
            try { response.put("error", "无法计算曝光，请提供 aperture、iso 和 ev100。"); }
            catch (Exception ignored) { return true; }
        }
        Message reply = Message.obtain(null, 2);
        Bundle data = new Bundle();
        data.putString("json", response.toString());
        reply.setData(data);
        try { request.replyTo.send(reply); } catch (RemoteException ignored) { /* caller disconnected */ }
        return true;
    }));

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }
}
