// Passes encrypted connections to the Gemini API over IPv6 and to nowhere else (see compose.gemini.yaml).
// TLS stays between the application and Google, so neither the key nor any text is readable here.
import { resolve6 } from "node:dns/promises"
import net from "node:net"

const HOST = "generativelanguage.googleapis.com"
const IDLE_MS = 120_000

const relay = net.createServer({ pauseOnConnect: true }, async (client) => {
  client.on("error", () => client.destroy())
  client.setTimeout(IDLE_MS, () => client.destroy())
  try {
    const addresses = await resolve6(HOST)
    const google = net.connect({ host: addresses[Math.floor(Math.random() * addresses.length)], port: 443 })
    google.setTimeout(IDLE_MS, () => google.destroy())
    google.on("error", (error) => { console.error("Gemini is unreachable:", error.code); client.destroy() })
    google.on("close", () => client.destroy())
    client.on("close", () => google.destroy())
    google.pipe(client)
    client.pipe(google)
  } catch (error) {
    console.error("Gemini has no IPv6 address:", error.code)
    client.destroy()
  }
})
relay.maxConnections = 200
relay.listen(8443, "0.0.0.0", () => console.log("Gemini relay is ready"))
process.on("SIGTERM", () => process.exit(0))
