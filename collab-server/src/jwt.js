// Verifies the HS256 tokens core-api issues. Same secret, same issuer.
import { createHmac, timingSafeEqual } from "node:crypto";

const b64url = (buf) => Buffer.from(buf).toString("base64url");

export function verifyJwt(token, secret, { issuer = "codecircle", now = Date.now() } = {}) {
  if (typeof token !== "string") throw new Error("missing token");
  const parts = token.split(".");
  if (parts.length !== 3) throw new Error("malformed token");
  const [h, p, sig] = parts;

  const header = JSON.parse(Buffer.from(h, "base64url").toString("utf8"));
  if (header.alg !== "HS256") throw new Error("unexpected alg");

  const expected = createHmac("sha256", secret).update(`${h}.${p}`).digest();
  const given = Buffer.from(sig, "base64url");
  if (given.length !== expected.length || !timingSafeEqual(given, expected)) throw new Error("bad signature");

  const claims = JSON.parse(Buffer.from(p, "base64url").toString("utf8"));
  if (claims.iss !== issuer) throw new Error("wrong issuer");
  if (typeof claims.exp !== "number" || claims.exp * 1000 <= now) throw new Error("expired");
  if (!claims.sub) throw new Error("no subject");
  return claims;
}

/** For tests: sign a token the way core-api does. */
export function signJwt(claims, secret) {
  const h = b64url(JSON.stringify({ alg: "HS256" }));
  const p = b64url(JSON.stringify(claims));
  const s = createHmac("sha256", secret).update(`${h}.${p}`).digest("base64url");
  return `${h}.${p}.${s}`;
}
