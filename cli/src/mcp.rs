//! The same requests over the Model Context Protocol on stdio. Starts without a game.

use crate::link::{Cancel, Error, Images};
use crate::lifecycle::Launches;
use crate::request::{Batch, Request, Shot, tools};
use crate::scenario;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::{self, BufRead, Write};
use std::sync::{Arc, Mutex};
use std::thread;

const VERSIONS: [&str; 4] = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
const INSTRUCTIONS: &str = "Drives a Minecraft client started from this Fabric checkout. Call mc_run \
{\"action\":\"start\",\"name\":\"...\"} to start one without a window or sound in its own test world, then mc_wait \
{\"for\":\"ready\"}, and mc_run {\"action\":\"stop\"} when done. A first start can take minutes. A game that the user or a shell \
started with `mcdev start` or `./gradlew -I \"$MCDEV_HOME/dev.gradle\" runClient` (or runServer) works too, and shows a window if the user wants to \
watch. mc_run never stops that one. Calls act on a private test world. Reads show the server unless side is client. Screen actions \
need the revision from mc_tree. For more than a few steps use mc_batch, which runs mcdev commands in one call, also test files: \
{\"commands\":[\"interact 0 65 2\",\"wait screen minecraft:generic_9x3\",\"tree\",\"click slot 0 --revision {revision}\"]}. To wait for \
time or any condition: mc_wait ticks and until. mc_state {\"target\":\"logs\"} has the game's log, and {\"target\":\"sounds\"} what can be heard. \
After editing resources, data or Java, call mc_reload, with changed for everything edited. Only if it answers restart_required, or for code that already ran such \
as registering a block or item, stop the game and start it again.";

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

fn call(launches: &Launches, params: &Value, cancel: &Cancel) -> Result<Vec<Value>, Error> {
    let name = params["name"].as_str().unwrap_or_default();
    let args = params.get("arguments").filter(|a| !a.is_null()).cloned().unwrap_or(json!({}));
    if name == "mc_run" {
        return launches.handle(args, cancel).map(|status| vec![json!({"type": "text", "text": status.to_string()})]);
    }
    if name == "mc_batch" {
        let batch: Batch = serde_json::from_value(args).map_err(|e| Error::new("bad_request", e.to_string()))?;
        let lines = batch.commands.filter(|c| !c.is_empty()).ok_or_else(|| Error::new("bad_request", "commands is required"))?;
        let mut steps = vec![];
        let failed = scenario::batch(&launches.run()?, &lines, batch.fresh == Some(true), batch.keep_going == Some(true), cancel, |step| steps.push(step))?;
        if failed > 0 {
            let message = format!("{failed} of {} commands failed", lines.len());
            return Err(Error { code: "batch_failed".into(), message, detail: Some(json!({"steps": steps, "not_run": lines.len().saturating_sub(steps.len())})) });
        }
        return Ok(vec![json!({"type": "text", "text": json!({"steps": steps}).to_string()})]);
    }
    let request = Request::from_tool(name, args).map_err(|e| Error::new("bad_request", e))?;
    let run = launches.run()?;
    let (mut result, mut images) = crate::dispatch(&run, &request, cancel)?;
    if let (Request::Shot(Shot { out: Some(out), .. }), Images::One(png)) = (&request, &images) {
        let file = run.root.join(out);
        std::fs::write(&file, png).map_err(|e| Error::new("write_failed", format!("{}: {e}", file.display())))?;
        result["file"] = json!(file);
        images = Images::None;
    }
    let mut content = vec![json!({"type": "text", "text": result.to_string()})];
    if let Images::One(png) = images {
        content.insert(0, json!({"type": "image", "data": base64(&png), "mimeType": "image/png"}));
    }
    Ok(content)
}

pub fn serve() {
    let active: Arc<Mutex<HashMap<String, Cancel>>> = Arc::default();
    let launches: Arc<Launches> = Arc::default();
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
                let launches = launches.clone();
                thread::spawn(move || {
                    let result = match call(&launches, &params, &cancel) {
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
