//! The same requests over the Model Context Protocol on stdio. Starts without a game.

use crate::link::{Cancel, Error, Images};
use crate::request::{Request, tools};
use crate::run::Run;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::{self, BufRead, Write};
use std::sync::{Arc, Mutex};
use std::thread;

const VERSIONS: [&str; 4] = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
const INSTRUCTIONS: &str = "Drives the Minecraft client or server started from this Fabric checkout with \
`MCDEV_HEADLESS=1 ./gradlew -I \"$MCDEV_HOME/dev.gradle\" runClient` (or runServer). MCDEV_HEADLESS=1 opens no window and plays no \
sound, and everything still works. Leave it out if the user wants to watch. Leave that task running and call mc_wait \
{\"for\":\"ready\"} first. Calls act on a private test world. Reads show the server unless side is client. Screen actions \
need the revision from mc_tree. mc_state {\"target\":\"logs\"} has the game's log, and {\"target\":\"sounds\"} what can be heard. \
After editing resources, data or Java, call mc_reload. Only if it answers restart_required, or for code that already ran such \
as registering a block or item, call mc_world {\"action\":\"stop\"} and run the Gradle task again.";

fn base64(bytes: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let bits = chunk.iter().fold(0u32, |n, b| n << 8 | u32::from(*b)) << (8 * (3 - chunk.len()));
        for i in 0..4 {
            out.push(if i <= chunk.len() { ALPHABET[(bits >> (18 - 6 * i)) as usize & 63] as char } else { '=' });
        }
    }
    out
}

fn write(message: &Value) {
    let mut out = io::stdout().lock();
    // A host that stopped reading has closed stdin too, which ends the process.
    let _ = writeln!(out, "{message}").and_then(|()| out.flush());
}

fn call(params: &Value, cancel: &Cancel) -> Result<Vec<Value>, Error> {
    let name = params["name"].as_str().unwrap_or_default();
    let args = params.get("arguments").filter(|a| !a.is_null()).cloned().unwrap_or(json!({}));
    let request = Request::from_tool(name, args).map_err(|e| Error::new("bad_request", e))?;
    let (result, images) = crate::dispatch(&Run::find()?, &request, cancel)?;
    let mut content = vec![json!({"type": "text", "text": result.to_string()})];
    if let Images::One(png) = images {
        content.insert(0, json!({"type": "image", "data": base64(&png), "mimeType": "image/png"}));
    }
    Ok(content)
}

pub fn serve() {
    let active: Arc<Mutex<HashMap<String, Cancel>>> = Arc::default();
    for line in io::stdin().lock().lines() {
        let Ok(line) = line else { break };
        if line.trim().is_empty() {
            continue;
        }
        let Ok(message) = serde_json::from_str::<Value>(&line) else {
            write(&json!({"jsonrpc": "2.0", "id": null, "error": {"code": -32700, "message": "parse error"}}));
            continue;
        };
        let method = message["method"].as_str().unwrap_or_default();
        let params = message.get("params").cloned().unwrap_or(json!({}));
        let Some(id) = message.get("id").cloned() else {
            if method == "notifications/cancelled" {
                if let Some(cancel) = active.lock().unwrap().get(&params["requestId"].to_string()) {
                    cancel.cancel();
                }
            }
            continue;
        };
        let result = match method {
            "initialize" => {
                let wanted = params["protocolVersion"].as_str().unwrap_or_default();
                let version = VERSIONS.iter().find(|v| **v == wanted).unwrap_or(&VERSIONS[0]);
                Ok(json!({
                    "protocolVersion": version,
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "mcdev", "version": env!("CARGO_PKG_VERSION")},
                    "instructions": INSTRUCTIONS,
                }))
            }
            "ping" => Ok(json!({})),
            "tools/list" => Ok(json!({"tools": tools().into_iter()
                .map(|(name, description, schema)| json!({"name": name, "description": description, "inputSchema": schema}))
                .collect::<Vec<_>>()})),
            "tools/call" => {
                // On its own thread, so a long wait does not hold up the next action.
                let key = id.to_string();
                let cancel = Cancel::default();
                active.lock().unwrap().insert(key.clone(), cancel.clone());
                let active = active.clone();
                thread::spawn(move || {
                    let result = match call(&params, &cancel) {
                        Ok(content) => json!({"content": content}),
                        Err(error) => json!({"content": [{"type": "text", "text": json!({"error": error}).to_string()}], "isError": true}),
                    };
                    active.lock().unwrap().remove(&key);
                    write(&json!({"jsonrpc": "2.0", "id": id, "result": result}));
                });
                continue;
            }
            _ => Err(json!({"code": -32601, "message": format!("unknown method {method}")})),
        };
        write(&match result {
            Ok(result) => json!({"jsonrpc": "2.0", "id": id, "result": result}),
            Err(error) => json!({"jsonrpc": "2.0", "id": id, "error": error}),
        });
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn base64_pads() {
        assert_eq!(super::base64(b""), "");
        assert_eq!(super::base64(b"f"), "Zg==");
        assert_eq!(super::base64(b"fo"), "Zm8=");
        assert_eq!(super::base64(b"foobar"), "Zm9vYmFy");
    }
}
