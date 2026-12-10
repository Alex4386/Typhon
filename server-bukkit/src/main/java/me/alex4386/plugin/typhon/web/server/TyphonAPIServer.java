package me.alex4386.plugin.typhon.web.server;

import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;

public class TyphonAPIServer {
    private Javalin app;
    private TyphonAPIRouter router;
    private TyphonAPIAuth auth;

    private boolean listenEnabled = false;
    private String host = "0.0.0.0";
    private int port = 18080;
    private boolean serveBundled = false;
    private String publicUrl = null; // optional override for public-facing URL
    private boolean issueTempToken = true;

    public void loadConfig(FileConfiguration config) {
        this.listenEnabled = config.getBoolean("web.connect.listen.enable", false);
        this.host = config.getString("web.connect.listen.host", "0.0.0.0");

        // Allow command-line / JVM flag override: -Dtyphon.web.port=8787
        String cliPort = System.getProperty("typhon.web.port");
        if (cliPort != null && !cliPort.isBlank()) {
            try {
                this.port = Integer.parseInt(cliPort.trim());
            } catch (NumberFormatException e) {
                TyphonPlugin.logger.error(VolcanoLogClass.WEB,
                        "Invalid typhon.web.port value: " + cliPort + ", using default 18080");
                this.port = 18080;
            }
        } else {
            this.port = config.getInt("web.connect.listen.port", 18080);
        }

        // Public URL override (e.g. CF Argo Tunnel)
        this.publicUrl = config.getString("web.connect.listen.publicUrl", null);

        // UI
        this.serveBundled = config.getBoolean("web.ui.serveBundled", false);

        // Auth
        this.issueTempToken = config.getBoolean("web.api.auth.issueTempToken", true);

        if (auth == null) {
            auth = new TyphonAPIAuth();
        }

        boolean allowAnonymous = config.getBoolean("web.api.auth.allowAnonymous", false);

        List<?> authList = config.getList("web.api.auth.tokens");
        auth.parseAuthConfig(authList);
        auth.setIssueTempTokenEnabled(issueTempToken);
        auth.setAllowAnonymous(allowAnonymous);
    }

    public void start() {
        if (!listenEnabled) return;

        auth = auth != null ? auth : new TyphonAPIAuth();
        router = new TyphonAPIRouter(auth);

        app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            if (serveBundled) {
                config.staticFiles.add("/web", Location.CLASSPATH);
            }

            config.bundledPlugins.enableCors(cors -> cors.addRule(rule -> rule.anyHost()));
        });

        // Root redirect to web dashboard (only if serving bundled UI)
        if (serveBundled) {
            app.get("/", ctx -> ctx.redirect("/web/"));
        }

        // All API methods delegate to the router (which handles auth per-route)
        app.get("/v1/*", ctx -> {
            TyphonAPIRequest request = TyphonAPIRequest.fromJavalinContext(ctx);
            TyphonAPIResponse response = router.dispatch(request);
            response.applyToJavalinContext(ctx);
        });

        app.post("/v1/*", ctx -> {
            TyphonAPIRequest request = TyphonAPIRequest.fromJavalinContext(ctx);
            TyphonAPIResponse response = router.dispatch(request);
            response.applyToJavalinContext(ctx);
        });

        app.put("/v1/*", ctx -> {
            TyphonAPIRequest request = TyphonAPIRequest.fromJavalinContext(ctx);
            TyphonAPIResponse response = router.dispatch(request);
            response.applyToJavalinContext(ctx);
        });

        app.patch("/v1/*", ctx -> {
            TyphonAPIRequest request = TyphonAPIRequest.fromJavalinContext(ctx);
            TyphonAPIResponse response = router.dispatch(request);
            response.applyToJavalinContext(ctx);
        });

        app.delete("/v1/*", ctx -> {
            TyphonAPIRequest request = TyphonAPIRequest.fromJavalinContext(ctx);
            TyphonAPIResponse response = router.dispatch(request);
            response.applyToJavalinContext(ctx);
        });

        try {
            app.start(host, port);
            TyphonPlugin.logger.log(VolcanoLogClass.WEB,
                    "API server started on " + host + ":" + port);
        } catch (Exception e) {
            TyphonPlugin.logger.error(VolcanoLogClass.WEB,
                    "Failed to start API server: " + e.getMessage());
            app = null;
        }
    }

    public void stop() {
        if (app != null) {
            try {
                app.stop();
                TyphonPlugin.logger.log(VolcanoLogClass.WEB, "API server stopped.");
            } catch (Exception e) {
                TyphonPlugin.logger.error(VolcanoLogClass.WEB,
                        "Error stopping API server: " + e.getMessage());
            }
            app = null;
        }

        router = null;
    }

    public boolean isEnabled() {
        return listenEnabled;
    }

    public boolean isRunning() {
        return app != null;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public boolean isServeBundled() {
        return serveBundled;
    }

    /**
     * Get the public-facing URL for this server.
     * If publicUrl is configured, use that. Otherwise derive from host:port.
     */
    public String getPublicUrl() {
        if (publicUrl != null) return publicUrl;
        String displayHost = "0.0.0.0".equals(host) ? "<your-server-ip>" : host;
        return "http://" + displayHost + ":" + port;
    }

    public boolean isIssueTempTokenEnabled() {
        return issueTempToken;
    }

    public TyphonAPIAuth getAuth() {
        return auth;
    }

    public TyphonAPIRouter getRouter() {
        return router;
    }
}
