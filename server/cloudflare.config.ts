import { bindings, defineConfig, exports } from "cf/config";
import * as entrypoint from "./src/index.ts" with { type: "cf-worker" };

export default defineConfig({
  worker: {
    name: "android-remote-assist",
    compatibilityDate: "2026-12-06",
    entrypoint,
    workersDev: true,
    domains: ["remote.wanwan.ccwu.cc"],
    observability: { enabled: true, headSamplingRate: 1, traces: { enabled: true, headSamplingRate: 1 } },
    env: {
      ROOMS: bindings.durableObject({ worker: "android-remote-assist", exportName: "RemoteRoom" }),
      GATES: bindings.durableObject({ worker: "android-remote-assist", exportName: "RequestGate" }),
      TURN_KEY_ID: bindings.secret(),
      TURN_KEY_API_TOKEN: bindings.secret(),
    },
    exports: {
      RemoteRoom: exports.durableObject({ storage: "sqlite" }),
      TrustedDevice: exports.durableObject({ storage: "sqlite" }),
      RequestGate: exports.durableObject({ storage: "sqlite" }),
    },
  },
});
