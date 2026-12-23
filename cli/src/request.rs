//! The requests shared by the CLI and MCP. The game validates and runs them.

use schemars::JsonSchema;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub type Pos = [i32; 3];

macro_rules! args {
    ($(#[$meta:meta])* $name:ident { $($(#[$fmeta:meta])* $field:ident : $ty:ty),* $(,)? }) => {
        $(#[$meta])*
        #[derive(Clone, Debug, Default, Serialize, Deserialize, JsonSchema)]
        #[serde(deny_unknown_fields, default)]
        pub struct $name {
            $($(#[$fmeta])* #[serde(skip_serializing_if = "Option::is_none")] pub $field: Option<$ty>,)*
            /// Deadline in milliseconds.
            #[serde(skip_serializing_if = "Option::is_none")]
            pub timeout_ms: Option<u64>,
        }
    };
}

macro_rules! names {
    ($name:ident { $($variant:ident),* $(,)? }) => {
        #[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize, JsonSchema)]
        #[serde(rename_all = "snake_case")]
        pub enum $name { $($variant),* }
    };
}

names!(StateTarget {
    Summary, Player, Block, Inventory, Entity, Events, Target, Environment, Region, Nearby, Nbt,
    Components, Registry, Tag, Recipe, Resource, Performance,
});
names!(Side { Server, Client });
names!(TreeView { Screen, Tooltip });
names!(ActAction {
    Look, Move, Use, Attack, Place, Interact, Key, Click, Type, Hover, Drag, Scroll, Dig, Goto, Follow,
});
names!(WorldAction { Command, Teleport, Setblock, Give, Save, Stop });
names!(WaitFor { Ready, Screen, Block, Event, Pause, Step, Resume, TickRate });
names!(ShotAction { Shot, Capture, Orbit, Pose, CameraReset, Hitboxes, ChunkBorders, Highlight, ClearHighlights });
names!(ReloadAction { Assets, Data, TweakList, TweakSet, TweakReset });
names!(Button { Left, Right, Middle });
names!(Direction { Forward, Back, Left, Right, Jump, Sneak });
names!(Face { Up, Down, North, South, East, West });

args!(State {
    /// What to read. Defaults to summary. player, block, inventory, entity, environment, region,
    /// nearby, nbt, registry, tag, recipe and performance read the server. target and resource
    /// read the client. events reads both.
    target: StateTarget,
    /// Block position for block, inventory, environment, nbt, or the first corner of region. inventory without a position reads the player.
    pos: Pos,
    /// Opposite inclusive corner for region (at most 4096 blocks).
    to: Pos,
    /// Entity UUID for entity or nbt.
    uuid: String,
    /// Dimension ID. Defaults to the player's dimension, or the overworld without a player.
    dimension: String,
    /// Read the authoritative server (default) or what the client currently sees. Supported by player, block, inventory and components.
    side: Side,
    /// Radius in blocks for nearby.
    radius: f64,
    /// Registry for registry or tag, such as item or minecraft:item.
    registry: String,
    /// Tag, recipe or resource file ID, or one registry entry.
    id: String,
    /// Only registry entries in this namespace.
    namespace: String,
    /// Menu slot for components, from tree. Omit to read the held item.
    slot: i32,
    /// Screen revision from tree. Required with slot.
    revision: i64,
    /// Event cursor returned by an earlier call. Returns only later events.
    after: String,
    /// Maximum number of events or entries.
    limit: u32,
});

args!(Tree {
    /// screen (default) lists the open screen. tooltip returns the tooltip drawn in the last frame.
    view: TreeView,
});

args!(Act {
    /// look: yaw/pitch or pos. move: direction and ticks. use, attack: hold for ticks, 1 by default.
    /// place: put the held block at pos, against a visible neighbour. interact: aim at pos and use
    /// it with the held item. dig: hold attack on pos until it breaks.
    /// key: a key such as escape, e or f3, or a mapping such as key.jump. click, hover, drag,
    /// scroll: slot, widget, part or xy on the open screen, with its revision. type: text.
    /// goto: walk to pos over clear terrain. follow: walk after an entity.
    action: ActAction,
    /// Block position.
    pos: Pos,
    /// Face to aim at. By default the first visible reachable face.
    face: Face,
    yaw: f32,
    pitch: f32,
    direction: Direction,
    /// Client ticks to hold an input, 1 to 1200. With follow, how long to follow, 200 by default.
    ticks: u32,
    /// Hold sprint while moving.
    sprint: bool,
    /// Menu slot ID from tree.
    slot: i32,
    /// Widget ID from tree.
    widget: i32,
    /// Part ID from tree, for something a mod draws itself.
    part: String,
    /// GUI-scaled screen coordinates.
    xy: [f64; 2],
    /// Destination slot for drag.
    to_slot: i32,
    /// Destination coordinates for drag.
    to_xy: [f64; 2],
    /// Screen revision returned by tree. Stale revisions are refused.
    revision: i64,
    button: Button,
    /// Keys to hold meanwhile, such as shift, control or alt.
    modifiers: Vec<String>,
    /// Two clicks in quick succession.
    double: bool,
    key: String,
    text: String,
    /// Scroll steps, positive is up. Without an open screen this moves the hotbar selection.
    amount: f64,
    /// Entity to interact with, attack or follow.
    uuid: String,
});

args!(World {
    /// command runs a Minecraft command as the player, or as the console without one. teleport,
    /// setblock and give are shortcuts. save saves the world. stop saves and shuts the game down.
    action: WorldAction,
    /// Command text, without a leading slash.
    command: String,
    /// Teleport destination. The feet are placed here.
    to: [f64; 3],
    yaw: f32,
    pitch: f32,
    /// Block position for setblock.
    pos: Pos,
    /// Block state for setblock, such as minecraft:chest[facing=north].
    block: String,
    /// Item for give, in /give syntax.
    item: String,
    count: u32,
    dimension: String,
});

args!(Wait {
    /// ready: world loaded and, on a client, a player and a rendered frame. screen, block, event:
    /// that condition. pause, step, resume: freeze server simulation, run exactly `ticks` more
    /// ticks, continue. tick_rate: run `ticks` ticks at up to `rate` per second.
    #[serde(rename = "for")]
    condition: WaitFor,
    /// Menu type, exact title or class from tree, or none.
    screen: String,
    pos: Pos,
    /// Block ID to wait for at pos.
    block: String,
    /// Event type such as pickup, screen, block, damage, death, or any.
    event: String,
    /// Event cursor. Retained events after it match immediately.
    after: String,
    ticks: u32,
    rate: f32,
    dimension: String,
});

args!(Shot {
    /// shot (default) returns the next completed frame. capture saves consecutive frames as
    /// numbered PNGs and returns their directory. orbit and pose move the camera without the
    /// player until camera_reset. hitboxes and chunk_borders toggle overlays. highlight outlines
    /// a block or entity.
    action: ShotAction,
    /// Framebuffer pixels: x, y, width, height.
    crop: [u32; 4],
    /// Frames to capture, 1 to 600.
    frames: u32,
    /// Block to orbit or highlight.
    pos: Pos,
    /// Entity to highlight.
    uuid: String,
    /// Camera position for pose.
    at: [f64; 3],
    yaw: f32,
    pitch: f32,
    /// Orbit distance in blocks, 5 by default.
    distance: f32,
    /// Orbit speed in degrees per second, 0 for a still view.
    speed: f32,
    /// Overlay state.
    on: bool,
    /// How long a camera, overlay or highlight lasts, 60 by default.
    seconds: f32,
});

args!(Reload {
    /// assets: a client resource file. data: a server data file. Both read the project's source
    /// file and report when the new content is in use. tweak_*: values a mod exposes for
    /// development.
    action: ReloadAction,
    /// File ID such as example:textures/block/lamp.png, or a tweak ID.
    id: String,
    /// New tweak value.
    value: Value,
});

#[derive(Clone, Debug)]
pub enum Request {
    State(State),
    Tree(Tree),
    Act(Act),
    World(World),
    Wait(Wait),
    Shot(Shot),
    Reload(Reload),
}

/// Tool name, description, and a schema built from the types above.
pub fn tools() -> Vec<(&'static str, &'static str, Value)> {
    fn schema<T: JsonSchema>() -> Value {
        let settings = schemars::generate::SchemaSettings::draft2020_12().with(|s| {
            s.inline_subschemas = true;
            s.meta_schema = None;
        });
        let mut value = settings.into_generator().into_root_schema_for::<T>().to_value();
        simplify(&mut value);
        if let Some(object) = value.as_object_mut() {
            object.remove("title");
        }
        value
    }
    vec![
        ("mc_state", "Read the running game: readiness, player, blocks, inventories, entities, registries, tags, recipes, resources, timings and recent events.", schema::<State>()),
        ("mc_tree", "List the open screen: menu type, slots, widgets, labels, bounds and the revision that screen actions need. Mods can also name what they draw themselves, on a screen or the HUD, as parts. Other custom drawing is only visible in mc_screenshot.", schema::<Tree>()),
        ("mc_act", "Give the player real input: look, move, use, attack, place, interact, dig, keys, and mouse actions on the open screen. Returns once input is dispatched; inspect the effect separately.", schema::<Act>()),
        ("mc_world", "Run Minecraft commands and set up the private test world, save it, or stop the game.", schema::<World>()),
        ("mc_wait", "Wait for a condition in the game, or control simulation time: pause, step, resume, tick_rate.", schema::<Wait>()),
        ("mc_screenshot", "Capture the next completed game frame, or a sequence of frames, and control the debug camera and overlays.", schema::<Shot>()),
        ("mc_reload", "Apply an edited resource or data file to the live game, or change a development value a mod exposes.", schema::<Reload>()),
    ]
}

/// Optional fields are simply not required. Dropping `null` and numeric formats keeps the schemas short.
fn simplify(value: &mut Value) {
    match value {
        Value::Object(map) => {
            map.remove("format");
            if map.get("default") == Some(&Value::Null) {
                map.remove("default");
            }
            if let Some(Value::Array(types)) = map.get_mut("type") {
                types.retain(|t| t != "null");
                if types.len() == 1 {
                    let only = types.remove(0);
                    map.insert("type".into(), only);
                }
            }
            if let Some(Value::Array(options)) = map.get_mut("anyOf") {
                options.retain(|o| o != &json!({"type": "null"}));
                if options.len() == 1 {
                    if let Value::Object(only) = options.remove(0) {
                        map.remove("anyOf");
                        for (key, item) in only {
                            map.entry(key).or_insert(item);
                        }
                    }
                }
            }
            if let Some(Value::Array(names)) = map.get_mut("enum") {
                names.retain(|n| !n.is_null());
            }
            map.values_mut().for_each(simplify);
        }
        Value::Array(items) => items.iter_mut().for_each(simplify),
        _ => {}
    }
}

impl Request {
    pub fn tool(&self) -> &'static str {
        match self {
            Request::State(_) => "mc_state",
            Request::Tree(_) => "mc_tree",
            Request::Act(_) => "mc_act",
            Request::World(_) => "mc_world",
            Request::Wait(_) => "mc_wait",
            Request::Shot(_) => "mc_screenshot",
            Request::Reload(_) => "mc_reload",
        }
    }

    pub fn from_tool(tool: &str, args: Value) -> Result<Request, String> {
        let bad = |e: serde_json::Error| e.to_string();
        Ok(match tool {
            "mc_state" => Request::State(serde_json::from_value(args).map_err(bad)?),
            "mc_tree" => Request::Tree(serde_json::from_value(args).map_err(bad)?),
            "mc_act" => Request::Act(serde_json::from_value(args).map_err(bad)?),
            "mc_world" => Request::World(serde_json::from_value(args).map_err(bad)?),
            "mc_wait" => Request::Wait(serde_json::from_value(args).map_err(bad)?),
            "mc_screenshot" => Request::Shot(serde_json::from_value(args).map_err(bad)?),
            "mc_reload" => Request::Reload(serde_json::from_value(args).map_err(bad)?),
            _ => return Err(format!("unknown tool {tool}")),
        })
    }

    pub fn args(&self) -> Value {
        match self {
            Request::State(a) => json!(a),
            Request::Tree(a) => json!(a),
            Request::Act(a) => json!(a),
            Request::World(a) => json!(a),
            Request::Wait(a) => json!(a),
            Request::Shot(a) => json!(a),
            Request::Reload(a) => json!(a),
        }
    }

    pub fn timeout_ms(&self) -> Option<u64> {
        match self {
            Request::State(a) => a.timeout_ms,
            Request::Tree(a) => a.timeout_ms,
            Request::Act(a) => a.timeout_ms,
            Request::World(a) => a.timeout_ms,
            Request::Wait(a) => a.timeout_ms,
            Request::Shot(a) => a.timeout_ms,
            Request::Reload(a) => a.timeout_ms,
        }
    }

    pub fn set_timeout(&mut self, timeout_ms: Option<u64>) {
        *match self {
            Request::State(a) => &mut a.timeout_ms,
            Request::Tree(a) => &mut a.timeout_ms,
            Request::Act(a) => &mut a.timeout_ms,
            Request::World(a) => &mut a.timeout_ms,
            Request::Wait(a) => &mut a.timeout_ms,
            Request::Shot(a) => &mut a.timeout_ms,
            Request::Reload(a) => &mut a.timeout_ms,
        } = timeout_ms;
    }

    pub fn is_wait_ready(&self) -> bool {
        matches!(self, Request::Wait(w) if w.condition == Some(WaitFor::Ready))
    }

    pub fn is_stop(&self) -> bool {
        matches!(self, Request::World(w) if w.action == Some(WorldAction::Stop))
    }
}
