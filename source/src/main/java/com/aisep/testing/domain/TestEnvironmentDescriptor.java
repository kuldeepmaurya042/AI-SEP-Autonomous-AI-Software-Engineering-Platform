package com.aisep.testing.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * {@code test-environment.yaml} from the test assets (SDD 9.5, FR-EXE-012): the services a suite's
 * tests run against, each built from a runtime profile. Parsed with SnakeYAML's safe constructor
 * (plain maps and lists only) and validated strictly.
 *
 * <pre>
 * baseUrl: http://web:8080
 * services:
 *   - name: web
 *     profile: python-app        # java-jar | node-app | python-app | static-web | service
 *     port: 8080
 *     build: ["pip install --no-index -r requirements.txt"]
 *     start: "python3 -m app"
 *     artifact: target/app.jar   # java-jar
 *     root: dist                 # static-web
 *     image: postgres            # service: an administrator-registered image name
 *     env: {APP_ENV: test}
 *     startupTimeoutSeconds: 60
 * </pre>
 */
public record TestEnvironmentDescriptor(@Nullable String baseUrl, List<Service> services) {

    public record Service(String name, String profile, int port, List<String> build, @Nullable String start,
            @Nullable String artifact, @Nullable String root, @Nullable String image, Map<String, String> env,
            int startupTimeoutSeconds) {

        /** The registered image name the profile runs on. */
        public String imageName() {
            return switch (profile) {
                case "java-jar" -> "java";
                case "node-app", "static-web" -> "node";
                case "python-app" -> "python";
                default -> image == null ? "" : image;
            };
        }

        /** The service's shell commands: build steps, then the start command of its profile. */
        public List<String> commands() {
            List<String> out = new ArrayList<>(build);
            switch (profile) {
                case "java-jar" -> out.add("exec java -jar " + quote(artifact));
                case "static-web" -> {
                    out.add("cat > /tmp/aisep-static.js <<'AISEP_STATIC'\n" + STATIC_SERVER + "\nAISEP_STATIC");
                    out.add("exec node /tmp/aisep-static.js " + quote(root == null ? "." : root) + " " + port);
                }
                default -> out.add(start);
            }
            return out;
        }
    }

    public static final Set<String> PROFILES = Set.of("java-jar", "node-app", "python-app", "static-web", "service");

    /** A small static file server for the static-web profile (no directory listings, no path escape). */
    static final String STATIC_SERVER = String.join("\n",
            "const http=require('http'),fs=require('fs'),path=require('path');",
            "const root=path.resolve(process.argv[2]);const port=+process.argv[3];",
            "const types={'.html':'text/html; charset=utf-8','.js':'text/javascript','.mjs':'text/javascript',"
                    + "'.css':'text/css','.json':'application/json','.svg':'image/svg+xml','.png':'image/png',"
                    + "'.ico':'image/x-icon','.txt':'text/plain'};",
            "http.createServer((q,r)=>{let p;try{p=decodeURIComponent(q.url.split('?')[0]);}catch(e){r.writeHead(400);return r.end();}",
            "let f=path.join(root,p);if(f!==root&&!f.startsWith(root+path.sep)){r.writeHead(403);return r.end();}",
            "fs.stat(f,(e,s)=>{if(!e&&s.isDirectory())f=path.join(f,'index.html');",
            "fs.readFile(f,(e2,d)=>{if(e2){r.writeHead(404);return r.end('Not found');}",
            "r.writeHead(200,{'Content-Type':types[path.extname(f)]||'application/octet-stream'});r.end(d);});});",
            "}).listen(port,'0.0.0.0');");

    /** Thrown for a descriptor that cannot be used; the message says why. */
    public static final class InvalidDescriptor extends Exception {
        public InvalidDescriptor(String message) {
            super(message);
        }
    }

    static String quote(@Nullable String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    public static TestEnvironmentDescriptor parse(String yaml) throws InvalidDescriptor {
        Object root;
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(10);
            options.setCodePointLimit(200_000);
            root = new Yaml(new SafeConstructor(options)).load(yaml);
        } catch (RuntimeException e) {
            throw new InvalidDescriptor("not valid YAML: " + e.getMessage());
        }
        if (!(root instanceof Map<?, ?> map)) {
            throw new InvalidDescriptor("the descriptor must be a mapping with 'services'");
        }
        for (Object key : map.keySet()) {
            if (!Set.of("baseUrl", "services").contains(String.valueOf(key))) {
                throw new InvalidDescriptor("unknown key '" + key + "'");
            }
        }
        String baseUrl = map.get("baseUrl") == null ? null : String.valueOf(map.get("baseUrl"));
        if (baseUrl != null && !baseUrl.matches("https?://[a-z][a-z0-9-]{0,30}(:\\d{1,5})?(/[A-Za-z0-9._~/-]*)?")) {
            throw new InvalidDescriptor("baseUrl must be http(s)://<service name>[:port][/path]");
        }
        if (!(map.get("services") instanceof List<?> list) || list.isEmpty() || list.size() > 5) {
            throw new InvalidDescriptor("'services' must list 1 to 5 services");
        }
        List<Service> services = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> s)) {
                throw new InvalidDescriptor("each service must be a mapping");
            }
            for (Object key : s.keySet()) {
                if (!Set.of("name", "profile", "port", "build", "start", "artifact", "root", "image", "env",
                        "startupTimeoutSeconds").contains(String.valueOf(key))) {
                    throw new InvalidDescriptor("unknown service key '" + key + "'");
                }
            }
            String name = str(s.get("name"));
            if (name == null || !name.matches("[a-z][a-z0-9-]{0,30}") || !names.add(name)) {
                throw new InvalidDescriptor("each service needs a unique name of lower-case letters, digits and hyphens");
            }
            String profile = str(s.get("profile"));
            if (profile == null || !PROFILES.contains(profile)) {
                throw new InvalidDescriptor(name + ": profile must be one of " + PROFILES);
            }
            int port;
            try {
                port = Integer.parseInt(String.valueOf(s.get("port")));
            } catch (NumberFormatException e) {
                throw new InvalidDescriptor(name + ": port must be a number");
            }
            if (port < 1024 || port > 65535) {
                throw new InvalidDescriptor(name + ": port must be 1024 to 65535 (services run unprivileged)");
            }
            List<String> build = new ArrayList<>();
            if (s.get("build") instanceof List<?> b) {
                for (Object o : b) {
                    build.add(String.valueOf(o));
                }
            } else if (s.get("build") != null) {
                throw new InvalidDescriptor(name + ": build must be a list of commands");
            }
            String start = str(s.get("start"));
            String artifact = str(s.get("artifact"));
            String rootDir = str(s.get("root"));
            String image = str(s.get("image"));
            switch (profile) {
                case "java-jar" -> {
                    if (artifact == null) {
                        throw new InvalidDescriptor(name + ": the java-jar profile needs 'artifact'");
                    }
                }
                case "static-web" -> {
                    if (start != null) {
                        throw new InvalidDescriptor(name + ": the static-web profile serves 'root' and takes no 'start'");
                    }
                }
                case "service" -> {
                    if (image == null || !image.matches("[a-z0-9][a-z0-9._-]{0,63}") || start == null) {
                        throw new InvalidDescriptor(name + ": the service profile needs a registered 'image' name and 'start'");
                    }
                }
                default -> {
                    if (start == null) {
                        throw new InvalidDescriptor(name + ": the " + profile + " profile needs 'start'");
                    }
                }
            }
            Map<String, String> env = new LinkedHashMap<>();
            if (s.get("env") instanceof Map<?, ?> e) {
                for (var entry : e.entrySet()) {
                    String k = String.valueOf(entry.getKey());
                    if (!k.matches("[A-Z_][A-Z0-9_]{0,63}")) {
                        throw new InvalidDescriptor(name + ": environment variable names are upper-case letters, digits and '_'");
                    }
                    env.put(k, String.valueOf(entry.getValue()));
                }
            } else if (s.get("env") != null) {
                throw new InvalidDescriptor(name + ": env must be a mapping");
            }
            int timeout = 60;
            if (s.get("startupTimeoutSeconds") != null) {
                try {
                    timeout = Integer.parseInt(String.valueOf(s.get("startupTimeoutSeconds")));
                } catch (NumberFormatException e) {
                    throw new InvalidDescriptor(name + ": startupTimeoutSeconds must be a number");
                }
                if (timeout < 5 || timeout > 600) {
                    throw new InvalidDescriptor(name + ": startupTimeoutSeconds must be 5 to 600");
                }
            }
            services.add(new Service(name, profile, port, List.copyOf(build), start, artifact, rootDir, image, Map.copyOf(env),
                    timeout));
        }
        if (baseUrl != null) {
            String host = baseUrl.replaceFirst("https?://", "").split("[:/]")[0];
            if (!names.contains(host)) {
                throw new InvalidDescriptor("baseUrl names '" + host + "', which is not one of the services");
            }
        }
        return new TestEnvironmentDescriptor(baseUrl, List.copyOf(services));
    }

    private static @Nullable String str(@Nullable Object o) {
        if (o == null) {
            return null;
        }
        String s = String.valueOf(o).strip();
        return s.isEmpty() ? null : s;
    }
}
