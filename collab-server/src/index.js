import { createClient } from "redis";
import { createCollabServer } from "./server.js";

const env = process.env;
const origins = (env.ALLOWED_ORIGINS || "http://localhost:*,http://127.0.0.1:*")
  .split(",").map((o) => new RegExp("^" + o.trim().replace(/[.]/g, "\\.").replace(/\*/g, "[^/]*") + "$"));

let redis = null;
if (env.REDIS_URL !== "") {
  // RESP2 works with every Redis version (RESP3 needs Redis 6+).
  const client = createClient({ url: env.REDIS_URL || "redis://localhost:6379", RESP: 2 });
  client.on("error", (e) => console.warn("redis:", e.message));
  await client.connect();
  const subscriber = client.duplicate();
  subscriber.on("error", (e) => console.warn("redis sub:", e.message));
  await subscriber.connect();
  redis = { client, subscriber };
}

const server = createCollabServer({
  port: Number(env.PORT) || 1234,
  jwtSecret: env.JWT_SECRET || "dev-only-secret-dev-only-secret-dev-only-secret-0123456789",
  coreApiUrl: env.CORE_API_URL || "http://localhost:8080",
  allowedOrigins: origins,
  redis,
});
const port = await server.listen();
console.log(`collab-server listening on ${port}`);

for (const sig of ["SIGINT", "SIGTERM"]) {
  process.on(sig, async () => {
    await server.close(); // saves every open document first
    await redis?.subscriber.quit();
    await redis?.client.quit();
    process.exit(0);
  });
}
