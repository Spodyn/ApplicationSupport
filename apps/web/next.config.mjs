import { developmentProxyRewrites, developmentPublicOrigin } from "./config/development-proxy.mjs"
import { parsePublicEnvironment } from "./config/public-environment.mjs"
import { fileURLToPath } from "node:url"

parsePublicEnvironment(process.env)

/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "standalone",
  poweredByHeader: false,
  outputFileTracingRoot: fileURLToPath(new URL("../../", import.meta.url)),
  allowedDevOrigins: developmentPublicOrigin(process.env)
    ? [developmentPublicOrigin(process.env).hostname] : [],
  images: {
    unoptimized: true,
  },
  async rewrites() {
    return developmentProxyRewrites(process.env, process.env.NODE_ENV)
  },
  async headers() {
    return [
      {
        source: "/sw.js",
        headers: [
          {
            key: "Cache-Control",
            value: "public, max-age=0, must-revalidate",
          },
          {
            key: "Service-Worker-Allowed",
            value: "/",
          },
        ],
      },
    ]
  },
}

export default nextConfig
