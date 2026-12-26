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
    ($name:ident { $($(#[$meta:meta])* $variant:ident),* $(,)? }) => {
        #[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize, JsonSchema)]
        #[serde(rename_all = "snake_case")]
        pub enum $name { $($(#[$meta])* $variant),* }
    };
}

names!(StateTarget {
    Summary, Player, Block, Inventory, Entity, Events, Target, Environment, Region,
    #[serde(alias = "entities")] Nearby, Nbt,
    Components, Registry, Tag, Recipe, Resource, Sounds, Performance, Logs,
});
names!(Side { Server, Client });
names!(Ground { Flat, Normal });
names!(TreeView { Screen, Tooltip });
names!(ActAction {
    Look, Move, Use, Attack, Place, Interact, Key, Close, Click, Type, Hover, Drag, Scroll, Dig, Goto, Follow,
});
names!(WorldAction { Command, Teleport, Setblock, Give, Seed, Save, Reset, Stop });
names!(WaitFor { Ready, Ticks, Until, Screen, Block, Event, Sound, Pause, Step, Resume, TickRate, Frames });
names!(ShotAction { Shot, Capture, Orbit, Pose, CameraReset, Hitboxes, ChunkBorders, Highlight, ClearHighlights });
names!(RecordAction { Record, Start, Stop });
names!(TraceAction { Start, Stop });
names!(LaunchAction { Start, Status, Stop, Select });
names!(Stage { Final, World, Ui });
names!(ReloadAction { Assets, Data, Java, TweakList, TweakSet, TweakReset, Changed });
/// Least severe first.
#[derive(Clone, Copy, Debug, PartialEq, PartialOrd, Serialize, Deserialize, JsonSchema)]
#[serde(rename_all = "snake_case")]
pub enum Level {
    Debug,
    Info,
    Warn,
    Error,
}
names!(Button { Left, Right, Middle });
names!(Direction { Forward, Back, Left, Right, Jump, Sneak });
names!(Face { Up, Down, North, South, East, West });

args!(State {
    /// What to read. Defaults to summary. player, block, inventory, entity, environment, region,
    /// nearby, nbt, registry, tag and recipe read the server. target and resource
    /// read the client. sounds, also from the client, has what is playing and what played recently, even
    /// though a headless game is silent. events and performance read both. performance has frame, CPU and GPU times
    /// of the last frames and tick times. logs reads the log and newest crash report from disk, also
    /// after the game ended.
    target: StateTarget,
    /// Block position for block, inventory, environment, nbt, the centre of nearby, or the first corner of region.
    /// inventory without a position reads the player.
    pos: Pos,
    /// Opposite inclusive corner for region (at most 4096 blocks).
    to: Pos,
    /// Entity UUID for entity or nbt.
    #[serde(alias = "entity")]
    uuid: String,
    /// Dimension ID. Defaults to the player's dimension, or the overworld without a player.
    dimension: String,
    /// Read the authoritative server (default) or what the client currently sees. Supported by player, block, inventory and components.
    side: Side,
    /// Radius in blocks for nearby, which lists the entities around the player or pos.
    radius: f64,
    /// Entity type for nearby, such as minecraft:pig.
    #[serde(rename = "type")]
    entity_type: String,
    /// Event types for events, separated by commas: screen, block, pickup, damage, death, chat.
    event: String,
    /// Registry for registry or tag, such as item or minecraft:item.
    registry: String,
    /// Tag, recipe or resource file ID, or one registry entry. With sounds, only this one.
    id: String,
    /// Only registry entries in this namespace.
    namespace: String,
    /// Menu slot for components, from tree. Omit to read the held item.
    slot: i32,
    /// Screen revision from tree. Required with slot.
    revision: i64,
    /// Cursor returned by an earlier call to events, sounds or logs. Returns only what came later.
    after: String,
    /// Maximum number of events, sounds or entries.
    limit: u32,
    /// Least severe log level for logs, info by default.
    level: Level,
    /// Only log entries with this text.
    contains: String,
});

args!(Tree {
    /// screen (default) lists the open screen. tooltip returns the tooltip drawn in the last frame.
    view: TreeView,
});

args!(Act {
    /// look: yaw/pitch, pos, at or uuid. move: direction and ticks. use, attack: hold for ticks, 1 by default.
    /// place: put the held block at pos, against a visible neighbour. interact: aim at pos and use
    /// it with the held item. dig: hold attack on pos until it breaks.
    /// key: a key such as escape, e or f3, or a mapping such as key.jump. close: close whatever screen
    /// is open, if any, where escape would open the pause menu if there is none. click, hover, drag,
    /// scroll: slot, widget, part or xy on the open screen, with its revision. type: text.
    /// goto: walk to pos around obstacles, with steps, jumps and short drops. follow: walk straight
    /// after an entity.
    action: ActAction,
    /// Block position.
    pos: Pos,
    /// Exact point to look at.
    at: [f64; 3],
    /// Positions goto passes on the way, in order.
    via: Vec<Pos>,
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
    #[serde(alias = "hold")]
    modifiers: Vec<String>,
    /// Two clicks in quick succession.
    double: bool,
    key: String,
    text: String,
    /// With type: replace what the text field holds instead of adding to it.
    replace: bool,
    /// With look: turn smoothly for this many seconds.
    over: f64,
    /// Scroll steps, positive is up. Without an open screen this moves the hotbar selection.
    amount: f64,
    /// Entity to look at, interact with, attack or follow.
    #[serde(alias = "entity")]
    uuid: String,
});

args!(World {
    /// command runs a Minecraft command as the player, or as the console without one. teleport,
    /// setblock and give are shortcuts. seed makes mobs, particles, drops and everything else random
    /// repeat: pause, build the scene, seed, then step. save saves the world. reset deletes the test world and everything
    /// in it, the player's items too, and starts a new one in the same game, in a few seconds. stop saves and shuts the
    /// game down.
    action: WorldAction,
    /// Command text, without a leading slash.
    command: String,
    /// client also finds commands that a mod registers on the client. server is the default.
    side: Side,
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
    /// Any whole number from 0 to 2147483647.
    seed: u32,
    dimension: String,
});

args!(Wait {
    /// ready: world loaded and, on a client, a player and a rendered frame. ticks: let `ticks` game ticks pass, also in
    /// a paused world. until: repeat `command` every tick until it succeeds, or until its result matches `result`, and
    /// fail with not_met after `ticks` or at the timeout. With `rate` faster than real time. screen, block, event:
    /// that condition. sound: one the player can hear. pause, step, resume: freeze server simulation, run exactly `ticks` more
    /// ticks, continue. tick_rate: run `ticks` ticks at up to `rate` per second. frames: let the
    /// client draw `frames` more frames and return their times.
    #[serde(rename = "for")]
    condition: WaitFor,
    /// Menu type, exact title or class from tree, or none.
    screen: String,
    pos: Pos,
    /// Block ID to wait for at pos.
    block: String,
    /// Command for until: a condition such as "if block 0 65 2 example:lamp[lit=true]", or any other command.
    command: String,
    /// With until: the result to wait for, a number or a range such as 5.. or 1..3.
    result: String,
    /// Event type: screen, block, pickup, damage, death, chat, or any. Several are separated by commas.
    event: String,
    /// Sound ID such as minecraft:block.chest.open, whichever of its files is picked. Omit for any.
    sound: String,
    /// Event cursor, also from sounds. Retained events after it match immediately.
    after: String,
    /// Game ticks to pass, or for until the most to wait.
    ticks: u32,
    /// Ticks per second for tick_rate and until, up to 10000.
    rate: f32,
    /// Frames for frames.
    frames: u32,
    dimension: String,
});

args!(Shot {
    /// shot (default) returns the next completed frame. capture saves consecutive frames as
    /// numbered PNGs and returns their directory. orbit and pose move the camera without the
    /// player until camera_reset. hitboxes and chunk_borders toggle overlays. highlight outlines
    /// a block or entity.
    action: ShotAction,
    /// final (default) is the whole frame. world leaves out the HUD and screens. ui is only those,
    /// on a transparent background.
    stage: Stage,
    /// With capture: advance the whole game by exactly 1/fps s between frames, however long each
    /// takes to draw.
    fixed: bool,
    /// Frames per second for fixed, 60 by default.
    fps: u32,
    /// With fixed: seed all randomness first, so the same scene gives the same frames.
    seed: u32,
    /// Framebuffer pixels: x, y, width, height.
    crop: [u32; 4],
    /// Frames to capture, 1 to 600.
    frames: u32,
    /// Block to orbit or highlight.
    pos: Pos,
    /// Entity to highlight.
    #[serde(alias = "entity")]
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
    /// With pose: move there smoothly for this many seconds, from the last pose or the player's eyes.
    over: f32,
    /// With shot: write the PNG to this file, relative to the project, instead of returning it.
    out: String,
});

args!(Record {
    /// record (default) films `seconds` and returns when the video is done. start returns once
    /// filming, and stop ends it and returns the file. Needs ffmpeg.
    action: RecordAction,
    /// File ending in .mp4 or .webm. By default a new one in the run directory.
    out: String,
    seconds: f32,
    /// Frames per second of the video, 60 by default.
    fps: u32,
    /// final (default) is the whole frame. world leaves out the HUD and screens. ui is only those,
    /// transparent in a .webm.
    stage: Stage,
    /// Framebuffer pixels: x, y, width, height.
    crop: [u32; 4],
    /// Advance the whole game by exactly 1/fps s between frames, so a slow frame does not show.
    fixed: bool,
    /// With fixed: seed all randomness first, so the same scene gives the same film.
    seed: u32,
    /// false leaves the sound out. Otherwise the video has what the player hears, and the reply says how loud it is.
    /// Not available from a game with a window.
    sound: bool,
});

args!(Trace {
    /// start begins measuring where client and server spend their time. stop writes a trace for
    /// Perfetto or chrome://tracing and returns the most expensive sections.
    action: TraceAction,
    /// Sections to return, by their own time.
    limit: u32,
});

args!(Reload {
    /// assets: a client resource file. data: a server data file. Both read the project's source
    /// file and report when the new content is in use, with one reload for all of ids. Without an ID they take every file
    /// edited since the last reload. changed: java, data and assets, whatever was edited. java: compile edited sources and replace
    /// their classes, mixins included. mc_state says in java_reload whether the game's Java takes "any
    /// change" or only new "method bodies" and refuses the rest with restart_required. tweak_*: values a mod exposes for development.
    action: ReloadAction,
    /// File ID such as example:textures/block/lamp.png, or a tweak ID.
    id: String,
    /// Several file IDs, instead of id.
    ids: Vec<String>,
    /// For a file in a resource or data pack that the mod bundles: the pack's directory name in resourcepacks. Only
    /// needed if the mod's own resources or another such pack have the same file.
    pack: String,
    /// New tweak value.
    value: Value,
});

args!(Launching {
    /// start launches the project's client headlessly and returns at once, then use mc_wait ready. Starting a run
    /// again that this server already started only reports it. status tells how far a run is and why a launch failed.
    /// stop saves and ends a game that this server started. select makes the other tools use a run that is already there.
    action: LaunchAction,
    /// Run with a test world of its own: 1 to 24 letters, digits, - or _. By default the one in use. start and select
    /// make it the one that all other tools use.
    name: String,
    /// Start a dedicated server instead of a client. Minecraft's EULA must have been accepted for it.
    server: bool,
    /// Framebuffer size of a new client, such as 1280x720. 854x480 by default.
    size: String,
    /// What a new test world is made of: flat, the default, or normal.
    terrain: Ground,
    /// Seed of normal terrain, 0 by default.
    seed: i64,
    /// Delete the run's test world first, which also allows other terrain.
    fresh: bool,
});

args!(Batch {
    /// Commands of the mcdev command line, each without the word mcdev, such as "setblock 0 65 2 minecraft:chest", or
    /// lines of a test file: expect PATH == VALUE, let NAME = PATH, fails CODE COMMAND, try COMMAND. {revision} and
    /// other {names} stand for values of earlier results. Also for test FILE..., sheet and diff.
    commands: Vec<String>,
    /// Continue after a step that failed.
    keep_going: bool,
    /// Reset the test world first.
    fresh: bool,
});

#[derive(Clone, Debug)]
pub enum Request {
    State(State),
    Tree(Tree),
    Act(Act),
    World(World),
    Wait(Wait),
    Shot(Shot),
    Record(Record),
    Trace(Trace),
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
        ("mc_run", "Start this project's own Minecraft client without a window, check on its startup, or stop it. Games started here also stop when this server ends. Others are left alone.", schema::<Launching>()),
        ("mc_state", "Read the running game: readiness, player, blocks, inventories, entities, registries, tags, recipes, resources, sounds, frame and tick times, recent events and logs.", schema::<State>()),
        ("mc_tree", "List the open screen: menu type, slots, widgets, labels, bounds and the revision that screen actions need. Mods can also name what they draw themselves, on a screen or the HUD, as parts. Other custom drawing is only visible in mc_screenshot.", schema::<Tree>()),
        ("mc_act", "Give the player real input: look, move, use, attack, place, interact, dig, keys, and mouse actions on the open screen. The reply says in changed what it did to the screen, slots, items and events, or false for nothing visible.", schema::<Act>()),
        ("mc_world", "Run Minecraft commands and set up the private test world, reset or save it, or stop the game.", schema::<World>()),
        ("mc_wait", "Wait for a number of ticks or a condition in the game, or control simulation time: pause, step, resume, tick_rate.", schema::<Wait>()),
        ("mc_screenshot", "Capture the next completed game frame, or a sequence of frames, and control the debug camera and overlays.", schema::<Shot>()),
        ("mc_record", "Film the game to a video file.", schema::<Record>()),
        ("mc_trace", "Find out which code takes the time in frames and ticks.", schema::<Trace>()),
        ("mc_batch", "Run several mcdev commands and checks in one call, up to the first that fails. Much faster than one call each. Returns each step's result.", schema::<Batch>()),
        ("mc_reload", "Apply an edited resource, data file or Java source to the live game, or change a development value a mod exposes.", schema::<Reload>()),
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

impl Reload {
    /// Several files take one reload together.
    pub fn files(action: ReloadAction, mut ids: Vec<String>, pack: Option<String>) -> Reload {
        let id = if ids.len() == 1 { ids.pop() } else { None };
        Reload { action: Some(action), ids: (id.is_none() && !ids.is_empty()).then_some(ids), id, pack, ..Reload::default() }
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
            Request::Record(_) => "mc_record",
            Request::Trace(_) => "mc_trace",
            Request::Reload(_) => "mc_reload",
        }
    }

    /// What the game is asked. It knows recordings as another way to capture frames.
    pub fn wire(&self) -> (&'static str, Value) {
        let mut args = self.args();
        let map = args.as_object_mut().expect("arguments are an object");
        map.remove("timeout_ms");
        if let Request::Record(record) = self {
            map.remove("out");
            let action = if record.action == Some(RecordAction::Stop) { "record_stop" } else { "record" };
            map.insert("action".into(), json!(action));
            return ("mc_screenshot", args);
        }
        if let Request::Shot(_) = self {
            map.remove("out");
        }
        (self.tool(), args)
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
            "mc_record" => Request::Record(serde_json::from_value(args).map_err(bad)?),
            "mc_trace" => Request::Trace(serde_json::from_value(args).map_err(bad)?),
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
            Request::Record(a) => json!(a),
            Request::Trace(a) => json!(a),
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
            Request::Record(a) => a.timeout_ms,
            Request::Trace(a) => a.timeout_ms,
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
            Request::Record(a) => &mut a.timeout_ms,
            Request::Trace(a) => &mut a.timeout_ms,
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
