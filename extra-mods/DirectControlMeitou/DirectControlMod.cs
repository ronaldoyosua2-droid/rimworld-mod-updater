// Direct Control (Meitou) for KenshiDroid (MeitouClient): WASD movement, a third / first person camera, attacks by key, block / perfect block /
// dodge, squad follow. Written for MeitouClient v0.28.1 (udarmolota/MeitouClient, branch android). Not a copy of the RE_Kenshi plugin: a new mod
// on Meitou's code-mod API.
using System;
using System.Collections;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Numerics;
using System.Reflection;
using Meitou.Data.Gameplay;
using Meitou.Data.Gameplay.Combat;
using Meitou.Data.Ui;
using Meitou.Game.Host;
using Meitou.Game.Host.Cameras;
using Meitou.Game.Host.Input;
using Meitou.Modding;
using Meitou.Simulation;
using Meitou.Simulation.Carrying;
using Meitou.Simulation.Combat;
using Meitou.Simulation.Dialogue;
using Meitou.Simulation.Items;
using Meitou.Simulation.Player;
using Meitou.Simulation.Trading;
using CharacterTask = Meitou.Simulation.Movement.CharacterTask;

namespace DirectControlMeitou;

/// <summary>Third person: the game's camera with the pointer, or a free camera the mouse turns with an aim dot in the middle.</summary>
public enum CameraStyle { Cursor, Free }

/// <summary>The mod's settings (Settings → Mods → Direct Control).</summary>
public sealed class DcSettings
{
    [Setting("Third person camera", Hint = "Cursor: the game's camera, clicks work. Free: the mouse turns the camera, aim with the dot in the middle, hold Alt for the pointer (it also shows while a menu or window is open)")]
    public CameraStyle CameraMode { get; set; } = CameraStyle.Cursor;

    [Setting("Free camera: Alt switches the pointer", Hint = "off: hold Alt for the pointer; on: tap Alt to switch it on and off")]
    public bool AltToggles { get; set; }

    [Setting("Free camera: mouse clicks act", Hint = "off: only the keys act (U attacks, N loots / opens / takes), so a trackpad tap does nothing; on: a left click does what the aim dot offers")]
    public bool ClicksAct { get; set; }

    [Setting("Free camera: reach to loot / open / take", Hint = "how close a body, container or item must be for the aim dot to offer it (world units)", Min = 10, Max = 80, Step = 1)]
    public float InteractRange { get; set; } = 35;

    [Setting("Third person: camera distance", Hint = "the starting distance; pinch / wheel zooms while playing", Min = 10, Max = 120, Step = 1)]
    public float Distance { get; set; } = 30;

    [Setting("Third person: camera angle", Hint = "how far the camera looks down (degrees)", Min = 0, Max = 45, Step = 1)]
    public float Angle { get; set; } = 14;

    [Setting("First person: eye height", Min = 10, Max = 24, Step = 0.5)]
    public float EyeHeight { get; set; } = 15.5f;

    [Setting("Move: point ahead of the character", Hint = "how far ahead each move order points (world units)", Min = 10, Max = 80, Step = 1)]
    public float StepAhead { get; set; } = 30;

    [Setting("Move: orders per second", Min = 2, Max = 10, Step = 1)]
    public int OrdersPerSecond { get; set; } = 5;

    [Setting("Camera smoothing", Hint = "0 = stuck to the character, higher = softer follow and turning", Min = 0, Max = 10, Step = 1)]
    public int Smoothing { get; set; } = 2;

    [Setting("Hard defence", Hint = "off (Assist): the character still blocks and dodges by itself; on: only when you press block / dodge")]
    public bool HardDefence { get; set; }

    [Setting("Perfect block: timing window (seconds)", Hint = "tap block this long before a blow lands for a sure block", Min = 0.1, Max = 0.5, Step = 0.05)]
    public float PerfectWindow { get; set; } = 0.25f;

    [Setting("Dodge: timing window (seconds)", Hint = "how long after pressing dodge a blow is dodged", Min = 0.2, Max = 0.8, Step = 0.05)]
    public float DodgeWindow { get; set; } = 0.4f;

    [Setting("Attack: reach to pick a target", Hint = "how far in front of the camera an enemy is picked (world units)", Min = 20, Max = 150, Step = 5)]
    public float TargetRange { get; set; } = 60;

    [Setting("Attack anyone", Hint = "off: the attack key only goes for enemies; on: anyone in front, townsfolk too (they and their faction will fight back)")]
    public bool AttackAnyone { get; set; }

    [Setting("Swing at the air", Hint = "the attack key with no target plays a swing (animation only, it hits nothing)")]
    public bool AirSwing { get; set; } = true;

    [Setting("Keep the weapon drawn (seconds)", Hint = "the attack key draws the weapon and keeps it out this long after the last press; 0 = as the game does", Min = 0, Max = 60, Step = 1)]
    public int KeepDrawn { get; set; } = 10;

    [Setting("Floor follows the character", Hint = "the shown floor changes when the character you control goes up or down one")]
    public bool FloorFollows { get; set; } = true;

    [Setting("Skip time: hours", Hint = "game hours per press; the game really runs, so training, hunger and healing go on", Min = 1, Max = 24, Step = 1)]
    public int SkipHours { get; set; } = 6;

    [Setting("Skip time: speed", Hint = "how fast the game runs while skipping; lower it if the phone struggles", Min = 2, Max = 20, Step = 1)]
    public int SkipSpeed { get; set; } = 10;

    [Setting("Skip time: stop when hunger falls to", Hint = "any of your characters; 300 = full; 0 = never stop for hunger", Min = 0, Max = 280, Step = 10)]
    public int SkipHunger { get; set; } = 150;

    [Setting("Skip time: stop for an enemy within", Hint = "world units from any of your characters (10 = 1 metre); 0 = only when attacked", Min = 0, Max = 800, Step = 25)]
    public int SkipEnemyRange { get; set; } = 250;

    [Setting("Squad follows", Hint = "your other selected characters follow the one you control")]
    public bool SquadFollows { get; set; } = true;

    [Setting("Show notices", Hint = "short lines at the top: on/off, block, perfect, dodge, attack")]
    public bool Notices { get; set; } = true;
}

public sealed class DirectControlMod : IMod
{
    const float CharacterHeight = 18;

    readonly DcSettings _s = new();
    readonly Stopwatch _clock = Stopwatch.StartNew();
    ModContext _c = null!;
    GuardSystem? _guard;   // the running world's (a new game or a load builds a new one)

    // set by the key presses (host thread), applied in the next frame
    volatile bool _toggleAsked, _viewAsked, _dodgeAsked, _attackAsked, _blockPressed;
    ModKeyAction? _blockKey;

    bool _on, _firstPerson, _moving, _aimSet, _broken;
    CharacterId _controlled;
    float _yaw, _pitch, _yawGoal, _pitchGoal;
    Vector3 _follow;
    bool _followSet;
    double _lastFrame, _lastOrder;
    Vector2 _lastDir;
    float _dist = -1, _distSetting = -1, _placedDist;
    float _placedYaw, _placedPitch;   // the strategy camera as it stood right after our last placing (its own limits applied)
    bool _placed;
    double _camLogAt;
    bool _edgeTaken; bool? _edgeWas;   // the game's Edge scrolling, off while Direct Control is on

    // what the world was last told
    CharacterId _manualFor;
    bool _manualSent, _holdSent, _blockStance, _rightHeld;
    double _pressAt = -1;          // the last attack press, for the swing timing log
    bool _waitSwing;
    CharacterId? _forcedTarget;   // an attack aimed with the free camera's dot
    // the free camera's aim dot
    enum AimKind { None, Attack, Loot, Open, Take, Talk }
    AimKind _aimKind;
    CharacterId _aimChar;
    string _aimFixture = "";
    int _aimItem;
    string _aimLabel = "";
    volatile bool _useAsked;
    bool _aimTrades;   // the one to talk to has nothing to say but trades
    volatile int _weaponAsked;   // 1 = swap, 2 = the back weapon, 3 = the belt weapon
    bool _useFree, _lastUseFree, _altCursor, _altWas, _leftHeld, _uiOpen, _clickHeld;
    readonly Overlay _aimWindow = new("aim"), _skipWindow = new("skip");
    List<CharacterId> _followers = new();
    // the floor the controlled character was last seen on, and the one it may be changing to
    int? _floorSeen, _floorNext;
    double _floorSince;
    // the time skip
    enum SkipKind { None, Hours, Morning }
    volatile int _skipAsked;
    bool _skipping;
    double _skipStart, _skipUntil, _skipSpeed, _skipBack, _skipRealStart;
    long _skipEpoch;
    string _skipLabel = " ";
    readonly Dictionary<CharacterId, BodyStatus> _skipBodies = new();
    readonly HashSet<CharacterId> _skipKnown = new();   // enemies already near when the skip started

    static FieldInfo? _hostField, _speedStepField, _speedShownField, _cameraSyncField, _configField;
    static MemberInfo? _sessionMember;
    static MethodInfo? _applyCamera;
    object? _host;

    public void Initialize(ModContext c)
    {
        _c = c;
        c.AddSettings(_s);
        c.AddKeyAction("toggle", "Direct Control on/off", _ => _toggleAsked = true, Binding.Of(Key.V));
        c.AddKeyAction("view", "Direct Control: third / first person", _ => _viewAsked = true, Binding.Of(Key.X));
        c.AddKeyAction("attack", "Direct Control: attack", _ => _attackAsked = true, Binding.Of(Key.U));
        _blockKey = c.AddKeyAction("block", "Direct Control: block / perfect block", _ => _blockPressed = true, Binding.Of(Key.G));
        c.AddKeyAction("dodge", "Direct Control: dodge", _ => _dodgeAsked = true, Binding.Of(Key.Z));
        c.AddKeyAction("interact", "Direct Control: loot / open / take / talk", _ => _useAsked = true, Binding.Of(Key.N));
        c.AddKeyAction("weapon", "Direct Control: swap back / belt weapon", _ => _weaponAsked = 1, Binding.Of(Key.Apostrophe));
        c.AddKeyAction("weapon-back", "Direct Control: use the back weapon (big)", _ => _weaponAsked = 2);
        c.AddKeyAction("weapon-belt", "Direct Control: use the belt weapon (small)", _ => _weaponAsked = 3);
        c.AddKeyAction("skip", "Skip time: some hours (again: stop)", _ => _skipAsked = (int)SkipKind.Hours, Binding.Of(Key.Slash));
        c.AddKeyAction("morning", "Skip time: until morning (again: stop)", _ => _skipAsked = (int)SkipKind.Morning, Binding.Of(Key.Backslash));
        c.AddWindow("aim", MyGuiReader.ParseLayout(AimLayout), BindAim);
        c.AddWindow("skip", MyGuiReader.ParseLayout(SkipLayout), bind => bind.Bindings.Text["dcSkip"] = _skipLabel);
        c.AddSystem("guard", _ => _guard = new GuardSystem(Console.WriteLine), SystemAnchor.End);
        c.AddSystem("draw", _ => new DrawSystem(), SystemAnchor.AfterPart(StandardParts.Combat));
        c.AddCombatMove((world, id, tick) => _guard?.AirMove(world, id, tick));
        c.AddFrame(Frame);
        c.Log("0.3.5 loaded: V on/off, X view, move keys walk, U attack, G block / perfect block, Z dodge, N loot / open / take / talk, ' swap weapon, Alt pointer (free camera), / skip hours, \\ skip to morning");
    }

    // ------------------------------------------------------------------ the frame

    void Frame(ModFrame f)
    {
        SkipTime(f);   // works with Direct Control off too
        if (_broken) return;
        var session = SessionOf(f);
        if (session is null) return;
        var rig = session.Camera;

        if (_toggleAsked)
        {
            _toggleAsked = false;
            if (_on) TurnOff(f, rig, "off");
            else TurnOn(f, rig);
        }
        if (_viewAsked)
        {
            _viewAsked = false;
            if (_on) { _firstPerson = !_firstPerson; Notice(f, _firstPerson ? "first person" : "third person"); }
        }
        if (!_on) { _attackAsked = _dodgeAsked = _blockPressed = _useAsked = false; _weaponAsked = 0; return; }

        // only a character of the player's, picked by the player: inspecting someone else changes nothing
        if (PickControlled(f) is not { } who) { TurnOff(f, rig, "off (select one of your characters)"); return; }
        if (who != _controlled)
        {
            StopMoving(f, send: true);
            ReleaseManual(f);
            SetBlockStance(f, false);
            _controlled = who;
            _aimSet = _followSet = _placed = false;
            _floorSeen = _floorNext = null;
            _c.Log("controlling " + Name(f, who));
        }

        var now = Find(f.Snapshot, who);
        if (now is null) return;
        var before = Find(f.PreviousSnapshot, who);
        var pos = before is null ? now.Position : Vector3.Lerp(before.Position, now.Position, Math.Clamp(f.Alpha, 0, 1));

        // which camera: first person and the Free style fly the free camera; Alt brings the pointer back (the game's camera)
        bool alt = f.Alt;
        if (_s.AltToggles) { if (alt && !_altWas) _altCursor = !_altCursor; }
        else _altCursor = alt;
        _altWas = alt;
        // a menu, an inventory, a conversation: the pointer comes back by itself
        bool ui = UiOpen(f, session);
        if (ui != _uiOpen)
        {
            _uiOpen = ui;
            _c.Log(ui ? "window open: pointer (" + string.Join(", ", f.OpenScreens) + ")" : "windows closed");
        }
        _useFree = !ui && (_firstPerson || _s.CameraMode == CameraStyle.Free && !_altCursor);
        if (_useFree != _lastUseFree) { _placed = false; _lastUseFree = _useFree; }

        FollowFloor(f, now);
        Camera(f, session, rig, now, pos);

        bool aiming = _useFree && rig.IsFree;
        if (aiming) Aim(f, now); else _aimKind = AimKind.None;
        SyncAimWindow(aiming);
        ClickLog(f);

        // down, knocked out, carried: hands off, so it gets up as the game has it
        if (now.Down)
        {
            StopMoving(f, send: false);
            _useAsked = false;
            _weaponAsked = 0;
            return;
        }

        Defend(f, who);
        if (_weaponAsked != 0) { Send(f, who, GuardCommand.Weapon, true, _weaponAsked); _weaponAsked = 0; }
        Use(f, who, aiming);
        Attack(f, who, now);
        SwingLog(f, now);
        Follow(f, who);
        if (!f.Paused) Steer(f, session, who, now.Position);
        if (_guard?.TakePerfect(who) == true) Notice(f, "PERFECT block");
        while (_guard?.TakeNote() is { } note) Notice(f, note);
    }

    CharacterId? PickControlled(ModFrame f)
    {
        var selected = f.Selected;
        bool Mine(CharacterId id) => Find(f.Snapshot, id) is { IsPlayer: true };
        if (f.Shown is { } shown && Contains(selected, shown) && Mine(shown)) return shown;
        if (_on && Contains(selected, _controlled) && Mine(_controlled)) return _controlled;
        foreach (var id in selected)
            if (Mine(id)) return id;
        return null;
    }

    static bool Contains(IReadOnlyList<CharacterId> list, CharacterId id)
    {
        foreach (var x in list)
            if (x == id) return true;
        return false;
    }

    void TurnOn(ModFrame f, CameraRig rig)
    {
        if (PickControlled(f) is not { } who) { Notice(f, "select one of your characters first", true); return; }
        _controlled = who;
        _aimSet = _followSet = _placed = false;
        _floorSeen = _floorNext = null;
        _lastFrame = _clock.Elapsed.TotalSeconds;
        _on = true;
        EdgeScroll(false);
        // the attack comes first: a Block stance left on by 0.3.0 - 0.3.2 (or a save made with it) goes off once
        _blockStance = true;
        SetBlockStance(f, false);
        _lastUseFree = !_useFree;
        Notice(f, "ON (" + (_firstPerson ? "first" : "third") + " person)");
        _c.Log("on: " + Name(f, who));
    }

    void TurnOff(ModFrame f, CameraRig rig, string why)
    {
        StopMoving(f, send: true);
        ReleaseManual(f);
        SetBlockStance(f, false);
        StopFollowers(f);
        _on = false;
        EdgeScroll(true);
        _aimKind = AimKind.None;
        SyncAimWindow(false);
        // back to the strategy camera, its pivot where the view meets the ground
        if (rig.IsFree) rig.TakeOver(rig.Current, true);
        Notice(f, why);
        _c.Log(why);
    }

    // ------------------------------------------------------------------ camera

    void Camera(ModFrame f, ClientSession session, CameraRig rig, CharacterSnapshot now, Vector3 pos)
    {
        double t = _clock.Elapsed.TotalSeconds;
        float dt = (float)Math.Clamp(t - _lastFrame, 0, 0.1);
        _lastFrame = t;
        float tau = _s.Smoothing * 0.03f;   // 0 = none, 5 = 0.15 s, 10 = 0.3 s
        float k = tau <= 0 ? 1 : 1 - MathF.Exp(-dt / tau);
        if (_distSetting != _s.Distance) { _distSetting = _s.Distance; _dist = _s.Distance; }

        if (!_aimSet)
        {
            _yaw = _yawGoal = Wrap(now.Yaw + MathF.PI);   // behind the character, looking the way it faces
            _pitch = _pitchGoal = _s.Angle * MathF.PI / 180;
            _placedDist = _dist;
            _aimSet = true;
        }
        else
        {
            // What the player turned / tilted / zoomed since our last placing (rotate keys, drag, wheel, pinch, zoom keys): measured against the
            // camera as it stood right AFTER that placing, its own limits already applied, so a clamp never reads as a turn (0.3.0 / 0.3.1 read it
            // against our own wanted values and the two pulled at each other: the camera stuck).
            if (_placed && !rig.IsFree && !_useFree)
            {
                float dYaw = Wrap(rig.Strategy.Yaw - _placedYaw);
                float dPitch = rig.Strategy.Pitch - _placedPitch;
                float ratio = _placedDist > 0 ? rig.Strategy.Distance / _placedDist : 1;
                _yawGoal = Wrap(_yawGoal + dYaw);
                _pitchGoal = Math.Clamp(_pitchGoal + dPitch, StrategyCamera.MinPitch, StrategyCamera.MaxPitch);
                if (MathF.Abs(ratio - 1) > 0.001f)
                {
                    _dist = Math.Clamp(_dist * ratio, KenshiCameraMin, 120);
                    // zoomed in to the nearest: first person
                    if (ratio < 1 && _dist <= KenshiCameraMin + 0.5f) { _firstPerson = true; Notice(f, "first person"); }
                }
            }
            else if (_placed && rig.IsFree && _useFree)
            {
                _yawGoal = Wrap(_yawGoal + Wrap(rig.Free.Yaw - _placedYaw));
                _pitchGoal = Math.Clamp(_pitchGoal + (rig.Free.Pitch - _placedPitch), StrategyCamera.MinPitch, StrategyCamera.MaxPitch);
            }
        }
        Zoom(f, session, rig);

        _yaw = Wrap(_yaw + Wrap(_yawGoal - _yaw) * k);
        _pitch += (_pitchGoal - _pitch) * k;
        if (!_followSet) { _follow = pos; _followSet = true; }
        _follow = Vector3.Lerp(_follow, pos, k);

        if (_firstPerson && _useFree) PlaceFirstPerson(rig, _follow);
        else if (_useFree) PlaceFreeThird(rig, _follow);
        else PlaceThirdPerson(rig, _follow);
        CameraLog(rig, pos, t);
    }

    /// <summary>Once a second while on: where the character and the camera are, for the bug report.</summary>
    void CameraLog(CameraRig rig, Vector3 pos, double t)
    {
        if (t < _camLogAt) return;
        _camLogAt = t + 1;
        var cur = rig.Current;
        static string V(Vector3 v) => $"{v.X:0},{v.Y:0},{v.Z:0}";
        const float deg = 180 / MathF.PI;
        _c.Log($"camera: {(_firstPerson ? "first" : "third")} {(rig.IsFree ? "free" : "strategy")}, char {V(pos)}, pivot {V(cur.Target)}, eye {V(cur.Eye)}, "
            + $"yaw {_yaw * deg:0}/{rig.Strategy.Yaw * deg:0}, pitch {_pitch * deg:0}/{rig.Strategy.Pitch * deg:0}, dist {_dist:0}/{rig.Strategy.Distance:0}, "
            + $"edge {(_edgeTaken ? "off" : "game")}");
    }

    const float KenshiCameraMin = 10;   // KenshiCamera.MinDistance: the strategy camera's nearest

    /// <summary>
    /// Third person: the game's own strategy camera, its pivot on the character, low behind it. Clicks, long presses, the context menu and
    /// outlines all work as usual (the free camera turns them off).
    /// </summary>
    void PlaceThirdPerson(CameraRig rig, Vector3 pos)
    {
        _pitch = Math.Clamp(_pitch, StrategyCamera.MinPitch, StrategyCamera.MaxPitch);
        rig.Place(new Vector2(pos.X, pos.Z), _yaw, _pitch, _dist, pos.Y + CharacterHeight);
        // what the camera really holds now (its limits applied): the next frame's turns and zooms are read against this
        _placedYaw = rig.Strategy.Yaw;
        _placedPitch = rig.Strategy.Pitch;
        _placedDist = rig.Strategy.Distance;
        _placed = true;
        // the host set this frame's camera before mods ran: hand it ours now, or it is drawn a frame late and the view shakes
        ApplyNow(rig.Current);
    }

    /// <summary>
    /// Third person, Free style: the free camera behind the character, the mouse turning it (the game's mouse look); no pointer, the aim dot in
    /// the middle picks what a click or the interact key acts on.
    /// </summary>
    void PlaceFreeThird(CameraRig rig, Vector3 pos)
    {
        var back = new Vector3(MathF.Cos(_pitch) * MathF.Sin(_yaw), MathF.Sin(_pitch), MathF.Cos(_pitch) * MathF.Cos(_yaw));
        var target = pos + new Vector3(0, CharacterHeight, 0);
        var eye = target + back * _dist;
        float ground = rig.EyeGroundAt(eye.X, eye.Z, eye.Y) + 2.5f;
        if (eye.Y < ground) eye.Y = ground;
        var forward = target - eye;
        if (forward.LengthSquared() < 1e-6f) forward = -back;
        forward = Vector3.Normalize(forward);
        var state = new CameraState(eye, forward, Vector3.UnitY, target, _yaw, _pitch, _dist, true);
        rig.TakeOver(state, false);
        _placedYaw = rig.Free.Yaw;
        _placedPitch = rig.Free.Pitch;
        _placed = true;
        ApplyNow(rig.Current);
    }

    /// <summary>First person: the free camera at the eyes (the game's free camera takes no clicks; zoom out or X for third person).</summary>
    void PlaceFirstPerson(CameraRig rig, Vector3 pos)
    {
        var back = new Vector3(MathF.Cos(_pitch) * MathF.Sin(_yaw), MathF.Sin(_pitch), MathF.Cos(_pitch) * MathF.Cos(_yaw));
        var forward = -back;
        var flat = new Vector3(forward.X, 0, forward.Z);
        if (flat.LengthSquared() > 1e-6f) flat = Vector3.Normalize(flat);
        var eye = pos + new Vector3(0, _s.EyeHeight, 0) + flat * 1.5f;
        float ground = rig.EyeGroundAt(eye.X, eye.Z, eye.Y) + 2.5f;
        if (eye.Y < ground) eye.Y = ground;
        var state = new CameraState(eye, forward, Vector3.UnitY, eye + forward * 20, _yaw, _pitch, 20, true);
        rig.TakeOver(state, false);
        _placedYaw = rig.Free.Yaw;
        _placedPitch = rig.Free.Pitch;
        _placed = true;
        ApplyNow(rig.Current);
    }

    /// <summary>
    /// Third person: zooming in at the nearest distance goes to first person. First person: the free camera turns wheel notches into fly speed
    /// steps; zooming out takes them back to third person.
    /// </summary>
    void Zoom(ModFrame f, ClientSession session, CameraRig rig)
    {
        if (!_useFree || !rig.IsFree) return;
        try
        {
            const BindingFlags priv = BindingFlags.Instance | BindingFlags.NonPublic;
            _speedStepField ??= typeof(FreeCamera).GetField("_speedStep", priv);
            _speedShownField ??= typeof(FreeCamera).GetField("_speedShownLeft", priv);
            if (_speedStepField?.GetValue(rig.Free) is not int notches || notches == 0) return;
            _speedStepField.SetValue(rig.Free, 0);
            _speedShownField?.SetValue(rig.Free, 0f);
            if (_firstPerson)
            {
                if (notches < 0) { _firstPerson = false; _dist = KenshiCameraMin + 4; Notice(f, "third person"); }
            }
            else
            {
                _dist = Math.Clamp(_dist * MathF.Pow(0.88f, notches), KenshiCameraMin, 120);
                if (notches > 0 && _dist <= KenshiCameraMin + 0.5f) { _firstPerson = true; Notice(f, "first person"); }
            }
        }
        catch (Exception e)
        {
            _c.Log("zoom unavailable: " + e.Message);
            _speedStepField = null;
        }
    }

    /// <summary>
    /// The game's Edge scrolling (the pointer at a screen edge pans the camera) off while Direct Control is on, put back as it was when it goes off.
    /// The host copies it to the camera every frame, so it is the setting itself that changes.
    /// </summary>
    void EdgeScroll(bool restore)
    {
        try
        {
            if (_host is null) return;
            _configField ??= _host.GetType().GetField("Config", BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic);
            var config = _configField?.GetValue(_host);
            var prop = config?.GetType().GetProperty("EdgeScroll");
            if (prop is null) return;
            if (!restore && !_edgeTaken)
            {
                _edgeWas = (bool?)prop.GetValue(config);
                prop.SetValue(config, (bool?)false);
                _edgeTaken = true;
                _c.Log("edge scrolling off while on");
            }
            else if (restore && _edgeTaken)
            {
                prop.SetValue(config, _edgeWas);
                _edgeTaken = false;
                _c.Log("edge scrolling back");
            }
        }
        catch (Exception e)
        {
            _c.Log("edge scrolling unavailable: " + e.Message);
        }
    }

    void ApplyNow(CameraState state)
    {
        if (_host is null) return;
        try
        {
            const BindingFlags any = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
            _cameraSyncField ??= _host.GetType().GetField("CameraSync", any);
            var sync = _cameraSyncField?.GetValue(_host);
            if (sync is null) return;
            _applyCamera ??= sync.GetType().GetMethod("ApplyCamera", any, null, new[] { typeof(CameraState) }, null);
            _applyCamera?.Invoke(sync, new object[] { state });
        }
        catch (Exception e)
        {
            _c.Log("same-frame camera unavailable: " + e.Message);
            _host = null;
        }
    }

    // ------------------------------------------------------------------ movement

    void Steer(ModFrame f, ClientSession session, CharacterId id, Vector3 at)
    {
        int ahead = (Held(f, session, InputAction.MoveForward) ? 1 : 0) - (Held(f, session, InputAction.MoveBack) ? 1 : 0);
        int side = (Held(f, session, InputAction.MoveRight) ? 1 : 0) - (Held(f, session, InputAction.MoveLeft) ? 1 : 0);
        if (ahead == 0 && side == 0) { StopMoving(f, send: true); return; }

        var fwd = new Vector2(-MathF.Sin(_yaw), -MathF.Cos(_yaw));   // the camera's forward and right on the ground
        var right = new Vector2(-fwd.Y, fwd.X);
        var dir = Vector2.Normalize(fwd * ahead + right * side);

        double t = _clock.Elapsed.TotalSeconds;
        bool turned = !_moving || Vector2.Dot(dir, _lastDir) < 0.94f;   // about 20 degrees
        if (!turned && t - _lastOrder < 1.0 / Math.Max(1, _s.OrdersPerSecond)) return;

        // the point ahead is found in the world, along the floor or stairs the character stands on (GuardSystem.Ahead)
        _c.Enqueue(new SteerCommand(id, dir, _s.StepAhead) { Tick = f.Tick });
        _lastOrder = t;
        _lastDir = dir;
        _moving = true;
    }

    void StopMoving(ModFrame f, bool send)
    {
        if (!_moving) return;
        _moving = false;
        if (send) _c.Enqueue(new StopCommand(new List<CharacterId> { _controlled }) { Tick = f.Tick });
    }

    // ------------------------------------------------------------------ squad

    /// <summary>The player's other selected characters follow the controlled one (the game's Follow order), given again when the group changes.</summary>
    void Follow(ModFrame f, CharacterId who)
    {
        if (!_s.SquadFollows) { StopFollowers(f); return; }
        var group = new List<CharacterId>();
        foreach (var id in f.Selected)
            if (id != who && Find(f.Snapshot, id) is { IsPlayer: true, Down: false }) group.Add(id);
        if (SameIds(group, _followers)) return;
        var dropped = new List<CharacterId>();
        foreach (var id in _followers)
            if (!Contains(group, id)) dropped.Add(id);
        if (dropped.Count > 0) _c.Enqueue(new StopCommand(dropped) { Tick = f.Tick });
        if (group.Count > 0) _c.Enqueue(new FollowOrder(group, who) { Tick = f.Tick });
        _followers = group;
        if (group.Count > 0) _c.Log($"squad follows: {group.Count}");
    }

    void StopFollowers(ModFrame f)
    {
        if (_followers.Count == 0) return;
        _c.Enqueue(new StopCommand(_followers) { Tick = f.Tick });
        _followers = new List<CharacterId>();
    }

    static bool SameIds(List<CharacterId> a, List<CharacterId> b)
    {
        if (a.Count != b.Count) return false;
        foreach (var x in a)
            if (!b.Contains(x)) return false;
        return true;
    }

    // ------------------------------------------------------------------ attack

    /// <summary>
    /// The attack key (or a right click on an enemy): an attack order on the target and a short window with the Block stance off, so the
    /// character starts one swing; the rest of the time the Block stance keeps it from swinging by itself. With no target, a swing at the air
    /// (animation only).
    /// </summary>
    void Attack(ModFrame f, CharacterId who, CharacterSnapshot me)
    {
        double t = _clock.Elapsed.TotalSeconds;
        CharacterId? target = null;
        bool asked = false;

        bool right = f.Held(MouseButton.Right);
        // the Free camera attacks by the key only (a trackpad tap is a click), unless the setting lets clicks act
        if (right && !_rightHeld && (!_useFree || _s.ClicksAct) && f.Hovered is { } hovered && Enemy(f, hovered)) { target = hovered; asked = true; }
        _rightHeld = right;

        if (_attackAsked)
        {
            _attackAsked = false;
            asked = true;
            target ??= _forcedTarget ?? (_aimKind == AimKind.Attack ? _aimChar : PickTarget(f, me));
            _forcedTarget = null;
            Send(f, who, GuardCommand.Draw, true, _s.KeepDrawn);
            if (target is null)
            {
                if (_s.AirSwing) _c.Enqueue(new GuardCommand(who, GuardCommand.AirSwing, true, 0) { Tick = f.Tick });
                Notice(f, _s.AirSwing ? "swing" : "no enemy in front");
                _c.Log($"attack: no target in front (in combat {me.InCombat}, combat mode {me.CombatMode}, threatened {me.Threatened}, "
                    + $"swinging {me.Attacking}, weapon drawn {me.WeaponDrawn}, {NearestOther(f, me)})");
            }
        }

        if (asked && target is { } aim)
        {
            _c.Enqueue(new AttackOrder(new List<CharacterId> { who }, aim) { Tick = f.Tick });
            SetBlockStance(f, false);
            Notice(f, "attack > " + Name(f, aim));
            float away = Find(f.Snapshot, aim) is { } at ? Vector3.Distance(at.Position, me.Position) : -1;
            _c.Log($"attack: {Name(f, aim)} at {away:0} (in combat {me.InCombat}, swinging {me.Attacking}, weapon drawn {me.WeaponDrawn})");
            _pressAt = t;
            _waitSwing = !me.Attacking;
        }
    }

    /// <summary>The nearest character that is not the player's, for the log: who an attack could have meant.</summary>
    string NearestOther(ModFrame f, CharacterSnapshot me)
    {
        CharacterSnapshot? best = null;
        float dist = float.MaxValue;
        foreach (var c in f.Snapshot.Characters)
        {
            if (c.IsPlayer) continue;
            float d = Vector3.Distance(c.Position, me.Position);
            if (d < dist) { dist = d; best = c; }
        }
        return best is null ? "nobody near" : $"nearest {best.Name} at {dist:0}, hostile {best.HostileToPlayer}, down {best.Down}";
    }

    /// <summary>How long from an attack press to the swing starting, and what held it back if none came: for the bug report.</summary>
    void SwingLog(ModFrame f, CharacterSnapshot me)
    {
        if (!_waitSwing) return;
        double ms = (_clock.Elapsed.TotalSeconds - _pressAt) * 1000;
        if (me.Attacking)
        {
            _waitSwing = false;
            Notice(f, "SWING");
            _c.Log($"swing: started {ms:0} ms after the press");
        }
        else if (ms > 3000)
        {
            _waitSwing = false;
            _c.Log($"swing: none 3 s after the press (in combat {me.InCombat}, combat mode {me.CombatMode}, threatened {me.Threatened})");
        }
    }

    // ------------------------------------------------------------------ the free camera's aim dot

    const string AimLayout = """
        <MyGUI type="Layout">
          <Widget type="Widget" skin="PanelEmpty" position_real="0 0 1 1" layer="Back" name="dcAimRoot">
            <Property key="NeedMouse" value="false"/>
            <Widget type="TextBox" skin="Kenshi_TextboxStandardText" position_real="0.46 0.45 0.08 0.1" name="dcCross">
              <Property key="TextAlign" value="Center VCenter"/>
              <Property key="NeedMouse" value="false"/>
              <Property key="FontName" value="Kenshi_PaintedTextFont_Medium"/>
            </Widget>
            <Widget type="TextBox" skin="Kenshi_TextboxStandardText" position_real="0.2 0.555 0.6 0.05" name="dcLabel">
              <Property key="TextAlign" value="Center VCenter"/>
              <Property key="NeedMouse" value="false"/>
            </Widget>
          </Widget>
        </MyGUI>
        """;

    /// <summary>The aim window's drawing: the dot, coloured by what it is on, and a line naming the action.</summary>
    void BindAim(UiWindowBind bind)
    {
        var b = bind.Bindings;
        string colour = _aimKind switch
        {
            AimKind.Attack => "1 0.25 0.2",
            AimKind.Loot => "1 0.85 0.3",
            AimKind.Open => "0.45 1 0.45",
            AimKind.Take => "0.6 0.85 1",
            AimKind.Talk => "1 0.8 0.35",
            _ => "1 1 1",
        };
        b.Text["dcCross"] = _aimKind == AimKind.None ? "+" : "( + )";
        b.Properties["dcCross"] = new Dictionary<string, string> { ["TextColour"] = colour };
        if (_aimKind == AimKind.None) { b.Text["dcLabel"] = " "; bind.Hide("dcLabel"); return; }
        b.Text["dcLabel"] = _aimLabel;
        b.Properties["dcLabel"] = new Dictionary<string, string> { ["TextColour"] = colour };
    }

    void SyncAimWindow(bool want) => Sync(_aimWindow, want);

    /// <summary>One of the mod's lines over the game: a window only because that is what a mod can draw text with.</summary>
    sealed class Overlay
    {
        public Overlay(string id) => Id = id;
        public readonly string Id;
        public bool Shown, Panel, Broken;
        public double Quiet;   // not opened again before this time
    }

    /// <summary>
    /// Opens or closes an overlay. A plain window is what Esc closes first, so up to 0.3.4 Esc closed the aim dot, which came right back, and the
    /// game menu never opened: the overlay is made a HUD panel, which Esc passes over. Should that fail, it stays away for a few seconds after an
    /// Esc, so the next one reaches the menu.
    /// </summary>
    void Sync(Overlay o, bool want)
    {
        if (o.Broken) return;
        try
        {
            double t = _clock.Elapsed.TotalSeconds;
            bool open = _c.Interface.IsWindowOpen(o.Id);
            if (o.Shown && want && !open && !o.Panel) o.Quiet = t + 4;
            if (want && !open && t >= o.Quiet)
            {
                _c.Interface.OpenWindow(o.Id);
                if (!o.Panel && MakePanel(o.Id))
                {
                    // opened again, so that it goes to the bottom, where the panels are
                    o.Panel = true;
                    _c.Interface.CloseWindow(o.Id);
                    _c.Interface.OpenWindow(o.Id);
                }
            }
            else if (!want && open) _c.Interface.CloseWindow(o.Id);
            o.Shown = want && _c.Interface.IsWindowOpen(o.Id);
        }
        catch (Exception e)
        {
            o.Broken = true;
            _c.Log($"line '{o.Id}' unavailable: {e.Message}");
        }
    }

    /// <summary>Marks one of the mod's registered windows as a HUD panel (MyGuiScreenHost's Panel, which mods can't ask for); false when it can't.</summary>
    bool MakePanel(string id)
    {
        try
        {
            const BindingFlags any = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
            static object? Member(object? on, string name) => on is null ? null
                : on.GetType().GetField(name, any)?.GetValue(on) ?? on.GetType().GetProperty(name, any)?.GetValue(on);
            var screens = Member(Member(Member(_host, "Player"), "FaithfulScreens"), "_screens") as IDictionary;
            var screen = screens?["mod:direct-control-meitou:" + id];
            var field = screen?.GetType().GetField("<Panel>k__BackingField", any);
            if (field is null) { _c.Log($"line '{id}': no panel, Esc may need two presses"); return false; }
            field.SetValue(screen, true);
            return true;
        }
        catch (Exception e)
        {
            _c.Log($"line '{id}': no panel, Esc may need two presses ({e.Message})");
            return false;
        }
    }

    // the game's screens that are worked with the pointer
    static readonly HashSet<string> PointerScreens = new()
    {
        "inventory", "stats", "overview", "menu", "title", "new-game", "save", "load", "import", "message", "bag", "loot", "loot-bag", "limbs",
        "trader", "building", "bench", "storage", "building-own", "bench-own", "storage-own", "build", "editor", "dialogue", "file", "prospect",
        "tutorials", "leveleditor", "character-trade",
    };

    /// <summary>Whether something is open that needs the pointer: one of the game's windows, or anything that pauses the game (the menu, settings).</summary>
    static bool UiOpen(ModFrame f, ClientSession session)
    {
        if (session.Simulation.RequestedPause) return true;
        foreach (string id in f.OpenScreens)
            if (PointerScreens.Contains(id)) return true;
        return false;
    }

    /// <summary>A click with the Alt pointer: what the game had under it, for the bug report (a click meant for a person that hit the ground).</summary>
    void ClickLog(ModFrame f)
    {
        bool right = f.Held(MouseButton.Right);
        if (right && !_clickHeld && _altCursor)
        {
            var on = f.Hovered is { } h ? Find(f.Snapshot, h) : null;
            _c.Log($"click: right with Alt at {f.Pointer.X:0},{f.Pointer.Y:0} of {f.ScreenSize.X:0}x{f.ScreenSize.Y:0}, on "
                + (on is null ? "nobody" : $"{on.Name} (can talk {on.CanTalk}, hostile {on.HostileToPlayer})"));
        }
        _clickHeld = right;
    }

    /// <summary>What the dot in the middle of the screen is on: an enemy, a body to loot, a container, an item on the ground (nearest along the view).</summary>
    void Aim(ModFrame f, CharacterSnapshot me)
    {
        _aimKind = AimKind.None;
        if (f.Ray(f.ScreenSize / 2) is not { } ray) return;
        var o = ray.Origin;
        var d = Vector3.Normalize(ray.Direction);
        float best = float.MaxValue;

        foreach (var c in f.Snapshot.Characters)
        {
            if (c.Id == me.Id || c.IsPlayer) continue;
            bool enemy = Enemy(f, c), body = c.Down;
            // someone peaceful on their feet may have something to say (never a hostile one: the game turns that talk into an attack)
            bool person = !body && !c.Animal && !c.HostileToPlayer && !c.FightsPlayer;
            if (!enemy && !body && !person) continue;
            if (Vector3.Distance(c.Position, me.Position) > (enemy || person ? _s.TargetRange : _s.InteractRange)) continue;
            float score = AimScore(o, d, c.Position + new Vector3(0, body ? 3 : 9, 0), 7);
            if (score < 0 || score >= best) continue;
            best = score;
            _aimChar = c.Id;
            if (person)
            {
                // the world is asked whether they talk (GuardSystem.AskTalk); the answer is here a moment later
                bool talks = _guard?.Talks(c.Id) == true;
                _guard?.AskTalk(me.Id, c.Id);
                if (talks || c.IsTrader || !enemy)
                {
                    _aimKind = talks || c.IsTrader ? AimKind.Talk : AimKind.None;
                    _aimTrades = !talks;
                    _aimLabel = $"{(talks ? "TALK" : "TRADE")}  {c.Name}   [N]";
                    continue;
                }
            }
            _aimKind = enemy ? AimKind.Attack : AimKind.Loot;
            _aimLabel = enemy ? $"ATTACK  {c.Name}   [U]"
                : c.NoLootGuilt ? $"SEARCH  {c.Name}   [N]" : $"SCAVENGE  {c.Name}  (theft)   [N]";
        }
        foreach (var spot in f.Snapshot.Containers)
        {
            if (Vector3.Distance(spot.Position, me.Position) > _s.InteractRange) continue;
            float score = AimScore(o, d, spot.Position + new Vector3(0, 4, 0), 8);
            if (score < 0 || score >= best) continue;
            best = score;
            _aimKind = AimKind.Open;
            _aimFixture = spot.Id;
            _aimLabel = f.Snapshot.TheftContainers.Contains(spot.Id) ? "OPEN  container  (theft)   [N]" : "OPEN  container   [N]";
        }
        foreach (var item in f.Snapshot.GroundItems)
        {
            if (Vector3.Distance(item.Position, me.Position) > _s.InteractRange) continue;
            float score = AimScore(o, d, item.Position + new Vector3(0, 1, 0), 4);
            if (score < 0 || score >= best) continue;
            best = score;
            _aimKind = AimKind.Take;
            _aimItem = item.Id;
            _aimLabel = $"TAKE  {item.Name}   [N]";
        }
        if (_aimKind == AimKind.Open) f.Outline(_aimFixture, new Vector4(0.45f, 1, 0.45f, 0.9f));
    }

    /// <summary>A point's distance along the view ray, plus a penalty for how far off the ray it is; -1 when behind or off by more than <paramref name="radius"/>.</summary>
    static float AimScore(Vector3 o, Vector3 d, Vector3 p, float radius)
    {
        var v = p - o;
        float along = Vector3.Dot(v, d);
        if (along <= 0) return -1;
        float off = (v - d * along).Length();
        return off > radius ? -1 : along + off * 2;
    }

    /// <summary>
    /// The interact key with the free camera: loots, opens or takes what the dot is on; never an attack. With the setting "mouse clicks act" a
    /// left click does the same and attacks too.
    /// </summary>
    void Use(ModFrame f, CharacterId who, bool aiming)
    {
        bool left = f.Held(MouseButton.Left);
        bool click = _s.ClicksAct && aiming && left && !_leftHeld;
        _leftHeld = left;
        bool key = _useAsked;
        _useAsked = false;
        if (!click && !key) return;

        var me = new List<CharacterId> { who };
        // hands free: the game waits for a sheathed weapon before some work
        if (_aimKind is AimKind.Loot or AimKind.Open or AimKind.Take) Send(f, who, GuardCommand.Draw, false);
        switch (aiming ? _aimKind : AimKind.None)
        {
            case AimKind.Attack:
                if (!click) break;   // the attack has its own key
                _forcedTarget = _aimChar;
                _attackAsked = true;
                break;
            case AimKind.Loot:
                _c.Enqueue(new OpenLootOrder(me, _aimChar) { Tick = f.Tick });
                Notice(f, "loot");
                _c.Log("loot: " + Name(f, _aimChar));
                break;
            case AimKind.Open:
                _c.Enqueue(new OpenContainerOrder(me, _aimFixture) { Tick = f.Tick });
                Notice(f, "open");
                _c.Log("open: " + _aimFixture);
                break;
            case AimKind.Take:
                _c.Enqueue(new PickUpItemOrder(me, _aimItem) { Tick = f.Tick });
                Notice(f, "take");
                _c.Log("take: item " + _aimItem);
                break;
            case AimKind.Talk:
                _c.Enqueue(_aimTrades ? new OpenTrade(who, _aimChar) { Tick = f.Tick } : new TalkOrder(who, _aimChar) { Tick = f.Tick });
                _moving = false;   // a stop for the move keys must not end the walk there
                Notice(f, (_aimTrades ? "trade > " : "talk > ") + Name(f, _aimChar));
                _c.Log((_aimTrades ? "trade: " : "talk: ") + Name(f, _aimChar));
                break;
            default:
                if (click) _attackAsked = true;   // a click on nothing: an attack as U (the nearest enemy in front, or a swing at the air)
                break;
        }
    }

    CharacterId? PickTarget(ModFrame f, CharacterSnapshot me)
    {
        var fwd = new Vector2(-MathF.Sin(_yaw), -MathF.Cos(_yaw));
        var at = new Vector2(me.Position.X, me.Position.Z);
        CharacterId? best = null;
        float bestScore = float.MaxValue;
        foreach (var c in f.Snapshot.Characters)
        {
            if (c.Id == me.Id || c.IsPlayer || c.Down || !Enemy(f, c)) continue;
            var d = new Vector2(c.Position.X, c.Position.Z) - at;
            float dist = d.Length();
            if (dist > _s.TargetRange) continue;
            float facing = dist < 1e-3f ? 1 : Vector2.Dot(d / dist, fwd);
            if (dist > 12 && facing < 0.35f) continue;   // in front of the camera (about 70 degrees), unless right next to us
            float score = dist * (2 - facing);
            if (score < bestScore) { bestScore = score; best = c.Id; }
        }
        return best;
    }

    bool Enemy(ModFrame f, CharacterId id) => Find(f.Snapshot, id) is { } c && Enemy(f, c);

    bool Enemy(ModFrame f, CharacterSnapshot c) => !c.IsPlayer && !c.Down && (_s.AttackAnyone || c.HostileToPlayer || c.FightsPlayer);

    /// <summary>The game's Block stance (the HUD's BLOCK order) on the controlled character: it defends but starts no attack.</summary>
    void SetBlockStance(ModFrame f, bool on)
    {
        if (on == _blockStance) return;
        _blockStance = on;
        _c.Enqueue(new OrdersCommand(new List<CharacterId> { _controlled }, CharacterOrders.Block, on) { Tick = f.Tick });
    }

    // ------------------------------------------------------------------ defence

    /// <summary>
    /// Tells the world the controlled character's defence: on (Assist or Hard), whether block is held, a block tap (perfect block window) and a
    /// dodge press. <see cref="GuardSystem"/> decides each blow.
    /// </summary>
    void Defend(ModFrame f, CharacterId who)
    {
        if (!_manualSent || _manualFor != who)
        {
            ReleaseManual(f);
            Send(f, who, GuardCommand.Manual, true, _s.HardDefence ? 1 : 0);
            _manualFor = who;
            _manualSent = true;
            _holdSent = false;
        }
        bool held = _blockKey?.Held ?? false;
        if (held != _holdSent)
        {
            Send(f, who, GuardCommand.Hold, held);
            _holdSent = held;
        }
        if (_blockPressed)
        {
            _blockPressed = false;
            Send(f, who, GuardCommand.Perfect, true, _s.PerfectWindow);
            Notice(f, "block");
        }
        if (_dodgeAsked)
        {
            _dodgeAsked = false;
            Send(f, who, GuardCommand.Dodge, true, _s.DodgeWindow);
            Notice(f, "dodge");
        }
    }

    void ReleaseManual(ModFrame f)
    {
        _dodgeAsked = _blockPressed = false;
        if (!_manualSent) return;
        Send(f, _manualFor, GuardCommand.Manual, false);
        _manualSent = false;
        _holdSent = false;
    }

    void Send(ModFrame f, CharacterId who, int kind, bool flag, float seconds = 0) =>
        _c.Enqueue(new GuardCommand(who, kind, flag, seconds) { Tick = f.Tick });

    // ------------------------------------------------------------------ floors

    /// <summary>
    /// The shown floor (PageUp / PageDown) goes along when the controlled character changes floor; between changes the keys work as always. The
    /// new floor has to hold for a moment, so a step on the stairs does not flip it back and forth.
    /// </summary>
    void FollowFloor(ModFrame f, CharacterSnapshot me)
    {
        if (!_s.FloorFollows) { _floorSeen = _floorNext = null; return; }
        int floor = me.HeldFloor is { } held ? held.Floor : f.InteriorAt(me.Position)?.Floor ?? 0;
        if (floor == _floorSeen) { _floorNext = null; return; }
        double t = _clock.Elapsed.TotalSeconds;
        if (_floorNext != floor) { _floorNext = floor; _floorSince = t; }
        if (_floorSeen is not null && t - _floorSince < 0.2) return;
        _c.Log($"floor: {(_floorSeen is { } was ? was.ToString() : "?")} -> {floor} (shown {f.ViewedFloor})");
        f.ViewedFloor = floor;
        _floorSeen = floor;
        _floorNext = null;
    }

    // ------------------------------------------------------------------ time skip

    const string SkipLayout = """
        <MyGUI type="Layout">
          <Widget type="Widget" skin="PanelEmpty" position_real="0.2 0.12 0.6 0.06" layer="Back" name="dcSkipRoot">
            <Property key="NeedMouse" value="false"/>
            <Widget type="TextBox" skin="Kenshi_TextboxStandardText" position_real="0 0 1 1" name="dcSkip">
              <Property key="TextAlign" value="Center VCenter"/>
              <Property key="NeedMouse" value="false"/>
              <Property key="FontName" value="Kenshi_PaintedTextFont_Medium"/>
            </Widget>
          </Widget>
        </MyGUI>
        """;

    /// <summary>
    /// The time skip: the game runs at a high speed until some hours have passed or the sun rises, so everything goes on as it would (training,
    /// hunger, healing). It ends early, back at 1x, when one of the player's characters is attacked, hurt, hungry or out cold, or an enemy comes
    /// near; a second press or a change of speed by the player ends it too.
    /// </summary>
    void SkipTime(ModFrame f)
    {
        var asked = (SkipKind)_skipAsked;
        _skipAsked = 0;
        var clock = f.Snapshot.Clock;
        double hours = clock.GameHours;

        if (!_skipping)
        {
            if (asked == SkipKind.None) return;
            if (SkipTrouble(f, starting: true) is { } no) { SkipNotice(f, "can't skip time: " + no, true); return; }
            double until = hours + Math.Max(1, _s.SkipHours);
            if (asked == SkipKind.Morning)
            {
                until = clock.Day * 24.0 + clock.Mode.Sunrise;
                if (until <= hours + 0.05) until += 24;
            }
            double speed = Math.Clamp(_s.SkipSpeed, 2, ModInterface.MaxSpeed);
            double was = _c.Interface.Speed;
            if (!_c.Interface.SetSpeed(speed)) { SkipNotice(f, "can't skip time: the game refused the speed", true); return; }
            _skipping = true;
            (_skipStart, _skipUntil, _skipSpeed) = (hours, until, speed);
            _skipBack = was > 0 ? was : 1;
            _skipEpoch = f.Snapshot.Epoch;
            _skipRealStart = _clock.Elapsed.TotalSeconds;
            SkipNotice(f, asked == SkipKind.Morning ? $"skipping to morning ({until - hours:0.0} h)" : $"skipping {until - hours:0} h");
            _c.Log($"skip: {asked}, hour {clock.HourOfDay:0.0}, {until - hours:0.00} h at {speed:0}x, {_skipBodies.Count} characters, {_skipKnown.Count} enemies already near");
        }
        else if (f.Snapshot.Epoch != _skipEpoch)
        {
            EndSkip(f, hours, null, "stopped (another game loaded)");   // the new game keeps its own speed
        }
        else if (_c.Interface.Speed != _skipSpeed)
        {
            EndSkip(f, hours, null, "stopped (speed changed)");   // the player chose a speed or paused: theirs stays
        }
        else if (asked != SkipKind.None) EndSkip(f, hours, _skipBack, "stopped");
        else if (SkipTrouble(f, starting: false) is { } why) EndSkip(f, hours, 1, "stopped: " + why, true);
        else if (hours >= _skipUntil) EndSkip(f, hours, _skipBack, "done");

        if (_skipping)
        {
            double left = Math.Max(0, _skipUntil - hours);
            _skipLabel = $"SKIPPING TIME   {(int)left} h {(int)(left * 60 % 60):00} min left   ({_skipSpeed:0}x)";
        }
        SyncSkipWindow(_skipping);
    }

    void EndSkip(ModFrame f, double hours, double? speed, string why, bool alarm = false)
    {
        _skipping = false;
        if (speed is { } s) _c.Interface.SetSpeed(s);
        double real = Math.Max(_clock.Elapsed.TotalSeconds - _skipRealStart, 0.001), passed = Math.Max(0, hours - _skipStart);
        SkipNotice(f, "time skip " + why, alarm);
        // what the phone managed: a game hour is 1200 / 11 seconds at 1x
        _c.Log($"skip: {why}; {passed:0.00} h in {real:0.0} s, really {passed * 1200 / 11 / real:0.0}x of {_skipSpeed:0}x");
        _skipBodies.Clear();
        _skipKnown.Clear();
    }

    /// <summary>
    /// What stops (or, <paramref name="starting"/>, prevents) a time skip, or null. Starting also notes how everyone is, so an old wound or an
    /// enemy already standing near (a prisoner, say) does not stop it, only a change for the worse.
    /// </summary>
    string? SkipTrouble(ModFrame f, bool starting)
    {
        if (starting) { _skipBodies.Clear(); _skipKnown.Clear(); }
        float limit = _s.SkipHunger / 100f;
        var mine = new List<CharacterSnapshot>();
        foreach (var c in f.Snapshot.Characters)
        {
            if (!c.IsPlayer) continue;
            mine.Add(c);
            string name = string.IsNullOrEmpty(c.Name) ? "a character" : c.Name;
            if (c.InCombat || c.Threatened) return name + (c.InCombat ? " is in a fight" : " is being attacked");
            if (c.Body is not { } b) continue;
            if (!_skipBodies.TryGetValue(c.Id, out var was)) { _skipBodies[c.Id] = b; continue; }
            if (b.Dead && !was.Dead) return name + " died";
            if (b.Unconscious && !was.Unconscious) return name + " is out cold";
            if (b.NeedsAid && !was.NeedsAid) return name + " needs first aid";
            if (b.Blood < was.Blood - 0.15f) return name + " is losing blood";
            if (b.WorstPart < was.WorstPart - 0.2f) return name + " is getting worse";
            if (limit > 0 && (Fell(was.Hunger, b.Hunger, limit) || Fell(was.Hunger, b.Hunger, 1) || Fell(was.Hunger, b.Hunger, 0.5f)))
                return $"{name} is hungry ({b.Hunger * 100:0})";
            // healing and eating move the marks up, so a later fall counts from there
            _skipBodies[c.Id] = was with
            {
                Dead = b.Dead, Unconscious = b.Unconscious, NeedsAid = b.NeedsAid,
                Blood = MathF.Max(was.Blood, b.Blood), WorstPart = MathF.Max(was.WorstPart, b.WorstPart), Hunger = b.Hunger,
            };
        }
        if (mine.Count == 0) return "no characters";

        float range = _s.SkipEnemyRange;
        if (range <= 0) return null;
        foreach (var e in f.Snapshot.Characters)
        {
            if (e.IsPlayer || e.Down || e.Imprisoned || e.Asleep || !(e.HostileToPlayer || e.FightsPlayer) || _skipKnown.Contains(e.Id)) continue;
            foreach (var c in mine)
            {
                if (Vector3.DistanceSquared(c.Position, e.Position) > range * range) continue;
                if (!starting) return "an enemy is near" + (string.IsNullOrEmpty(e.Name) ? "" : $" ({e.Name})");
                _skipKnown.Add(e.Id);
                break;
            }
        }
        return null;
    }

    static bool Fell(float from, float to, float mark) => from > mark && to <= mark;

    void SkipNotice(ModFrame f, string text, bool error = false) => f.Notify(text, error);   // always shown: the player asked for the skip

    void SyncSkipWindow(bool want) => Sync(_skipWindow, want);

    // ------------------------------------------------------------------ helpers

    static bool Held(ModFrame f, ClientSession session, InputAction action)
    {
        foreach (var b in f.Bindings(action))
            if (session.Input.IsHeld(b)) return true;
        return false;
    }

    static CharacterSnapshot? Find(WorldSnapshot? snap, CharacterId id)
    {
        if (snap is null) return null;
        foreach (var c in snap.Characters)
            if (c.Id == id) return c;
        return null;
    }

    static string Name(ModFrame f, CharacterId id) => Find(f.Snapshot, id) is { Name: { Length: > 0 } n } ? n : id.ToString();

    void Notice(ModFrame f, string text, bool error = false)
    {
        if (_s.Notices || error) f.Notify("Direct Control: " + text, error);
    }

    static float Wrap(float a)
    {
        while (a > MathF.PI) a -= 2 * MathF.PI;
        while (a < -MathF.PI) a += 2 * MathF.PI;
        return a;
    }

    /// <summary>The host's session behind a frame (camera rig and input): v0.28.1 has no camera API for mods yet.</summary>
    ClientSession? SessionOf(ModFrame f)
    {
        try
        {
            _hostField ??= typeof(ModFrame).GetField("_host", BindingFlags.Instance | BindingFlags.NonPublic)
                ?? throw new MissingFieldException("ModFrame._host");
            var host = _hostField.GetValue(f) ?? throw new NullReferenceException("host");
            _host = host;
            if (_sessionMember is null)
            {
                const BindingFlags any = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
                _sessionMember = (MemberInfo?)host.GetType().GetField("Session", any) ?? host.GetType().GetProperty("Session", any)
                    ?? throw new MissingMemberException("GameHost.Session");
            }
            return _sessionMember switch
            {
                FieldInfo fi => fi.GetValue(host) as ClientSession,
                PropertyInfo pi => pi.GetValue(host) as ClientSession,
                _ => null,
            };
        }
        catch (Exception e)
        {
            _broken = true;
            _c.Log("this MeitouClient version doesn't match the mod (" + e.Message + "): Direct Control is off");
            f.Notify("Direct Control: this KenshiDroid version isn't supported yet (see the log)", true);
            return null;
        }
    }
}

/// <summary>
/// The controlled character's defence and air swings: <see cref="Manual"/> on/off (Seconds 1 = Hard), block <see cref="Hold"/> held/released,
/// a block tap (<see cref="Perfect"/>, a window of Seconds), <see cref="Dodge"/> pressed (a window of Seconds), an <see cref="AirSwing"/>, the
/// weapon drawn for Seconds or let go (<see cref="Draw"/>, <see cref="DrawSystem"/>), the other weapon (<see cref="Weapon"/>, Seconds 1 = swap, 2 = back, 3 = belt). Queued
/// by the frame, handled by <see cref="GuardSystem"/> at the next tick.
/// </summary>
public sealed record GuardCommand(CharacterId Who, int Kind, bool Flag, float Seconds) : SimCommand
{
    public const int Manual = 0, Hold = 1, Dodge = 2, Perfect = 3, AirSwing = 4, Draw = 5, Weapon = 6;
}

/// <summary>The move keys: walk <paramref name="Ahead"/> units along <paramref name="Dir"/> (X, Z) from where the character stands.</summary>
public sealed record SteerCommand(CharacterId Who, Vector2 Dir, float Ahead) : SimCommand;

/// <summary>
/// Decides the controlled character's defence against each blow (MeitouClient's defence filter). Assist: the game's own defence, a perfect
/// block within the tap window, a dodge within the dodge window. Hard: no defence at all unless block is held (the game's block roll), plus
/// the perfect block and the dodge. Everyone else defends as the game decides. Also plays air swings (animation only).
/// </summary>
sealed class GuardSystem : ITickSystem, ICombatDefenceFilter
{
    sealed class Guard
    {
        public bool Hard, Holding;
        public long DodgeUntil = -1, PerfectUntil = -1;
    }

    readonly record struct Swing(long Start, long End, int Technique);

    readonly Action<string> _log;
    // written only in Inputs (the serial input phase), read in the combat act phase and the animation step: never at the same time
    readonly Dictionary<CharacterId, Guard> _guards = new();
    readonly Dictionary<CharacterId, Swing> _swings = new();
    // what each guarded fighter's weapon moves are, from its own asks (each defender asks on one thread)
    readonly ConcurrentDictionary<CharacterId, int> _lastPick = new();
    // perfect blocks the frame shows (host thread reads)
    readonly ConcurrentQueue<CharacterId> _perfects = new();
    IReadOnlyList<CombatTechnique>? _techniques;
    CombatSystem? _combat;
    int _asks;

    public GuardSystem(Action<string> log) => _log = log;

    void Log(string s) => _log("mod       direct-control-meitou: " + s);

    public void Inputs(World world, IReadOnlyList<SimCommand> commands)
    {
        if (_techniques is null)
        {
            foreach (var system in world.Systems)
                if (system is CombatSystem combat) { _combat = combat; _techniques = combat.Techniques; break; }
            Log(_techniques is null ? "guard: no combat system found" : $"guard: ready, {_techniques.Count} techniques");
        }
        SteerCommand? steer = null;
        foreach (var command in commands)
        {
            if (command is SteerCommand asked) { steer = asked; continue; }
            // the keys let go in the same tick: the walk must not start after the stop
            if (command is StopCommand stop && steer is not null)
                foreach (var id in stop.Characters)
                    if (id == steer.Who) { steer = null; break; }
            if (command is not GuardCommand g) continue;
            long Window(float seconds) => world.Tick + (long)MathF.Ceiling(seconds / Math.Max(world.TickSeconds, 1e-4f));
            switch (g.Kind)
            {
                case GuardCommand.Manual:
                    if (g.Flag) _guards[g.Who] = new Guard { Hard = g.Seconds >= 1 };
                    else _guards.Remove(g.Who);
                    Log($"guard: {(g.Flag ? (g.Seconds >= 1 ? "hard" : "assist") : "off")} for {g.Who}");
                    break;
                case GuardCommand.Hold:
                    if (_guards.TryGetValue(g.Who, out var held)) held.Holding = g.Flag;
                    break;
                case GuardCommand.Perfect:
                    if (_guards.TryGetValue(g.Who, out var perfect)) perfect.PerfectUntil = Window(g.Seconds);
                    break;
                case GuardCommand.Dodge:
                    if (_guards.TryGetValue(g.Who, out var dodging)) dodging.DodgeUntil = Window(g.Seconds);
                    break;
                case GuardCommand.Weapon:
                    ChangeWeapon(world, g.Who, (int)g.Seconds);
                    break;
                case GuardCommand.AirSwing:
                    var kind = WeaponOf(world, g.Who);
                    int tech = AirTechnique(g.Who, kind);
                    if (tech >= 0)
                    {
                        var t = _techniques![tech];
                        float seconds = Math.Clamp(t.NumFrames / 30f / Math.Max(t.AnimSpeedMult, 0.1f), 0.4f, 1.6f);
                        _swings[g.Who] = new Swing(world.Tick, Window(seconds), tech);
                        // anything but None: the game plays something of its own and the swing does not show
                        Log($"air swing: {t.Name} ({kind?.ToString() ?? "?"}), {seconds:0.00} s, held back by {_combat?.ModMoveBlockOf(world, g.Who).ToString() ?? "?"}");
                    }
                    else Log($"air swing: no swing technique for {kind?.ToString() ?? "this weapon"}");
                    break;
            }
        }
        if (steer is not null) Walk(world, steer);
        CheckWeapon(world);
        AnswerTalk(world);
        // drop finished swings
        if (_swings.Count > 0)
        {
            List<CharacterId>? done = null;
            foreach (var (id, s) in _swings)
                if (world.Tick > s.End) (done ??= new()).Add(id);
            if (done is not null) foreach (var id in done) _swings.Remove(id);
        }
    }

    // ---- walking

    const float Stride = 2.5f, StrideRise = 6.5f;   // how the surface ahead is felt out: steep stairs climb about as much as they go forward
    long _stairLogAt;

    /// <summary>Turns the move keys into the game's move order, its point on the surface ahead.</summary>
    void Walk(World world, SteerCommand steer)
    {
        if (!world.Characters.TryResolveNext(steer.Who, out int slot)) return;
        var at = world.Characters.Previous[slot].Position;
        var point = Ahead(world.Walkability, at, steer.Dir, steer.Ahead);
        world.Defer(new MoveOrder(new List<CharacterId> { steer.Who }, point) { Tick = world.Tick + 1 });
        if (MathF.Abs(point.Y - at.Y) > 3 && world.Tick >= _stairLogAt)
        {
            _stairLogAt = world.Tick + 30;
            Log($"steps: from {at.X:0},{at.Y:0},{at.Z:0} to {point.X:0},{point.Y:0},{point.Z:0}");
        }
    }

    /// <summary>
    /// The point the keys walk to. Up to 0.3.4 it was at the character's own height, so on stairs it lay under (or over) the steps, on another
    /// floor, and the game walked there or nowhere. Now the surface is followed step by step; where it climbs or drops, the point is on it, and
    /// a direction that soon leaves the stairs is turned a little to stay on them. On the level it is the point straight ahead, as before, so the
    /// game's path still goes round furniture.
    /// </summary>
    static Vector3 Ahead(IWalkability ground, Vector3 at, Vector2 dir, float reach)
    {
        var (length, end) = Feel(ground, at, dir, reach);
        bool Slopes(Vector3 p) => MathF.Abs(p.Y - at.Y) > 3;
        float enough = MathF.Min(10, reach * 0.8f);
        if (length < enough)
            foreach (float degrees in (ReadOnlySpan<float>)[15, -15, 30, -30, 45, -45])
            {
                float a = degrees * MathF.PI / 180, cos = MathF.Cos(a), sin = MathF.Sin(a);
                var turned = new Vector2(dir.X * cos - dir.Y * sin, dir.X * sin + dir.Y * cos);
                var (far, there) = Feel(ground, at, turned, reach);
                if (far >= enough && Slopes(there)) return there;
            }
        return Slopes(end) && length >= Stride * 2 ? end : at + new Vector3(dir.X, 0, dir.Y) * reach;
    }

    /// <summary>How far the surface runs on from a point along a direction without a gap or a jump in height, and where that ends.</summary>
    static (float Length, Vector3 End) Feel(IWalkability ground, Vector3 at, Vector2 dir, float reach)
    {
        var last = at;
        float length = 0;
        int missed = 0;
        for (float d = Stride; d <= reach + 0.01f; d += Stride)
        {
            float x = at.X + dir.X * d, z = at.Z + dir.Y * d;
            // one stride may miss (a seam in the mesh), and then the next has twice the height to make
            if (ground.TryStand(x, z, last.Y, out float y) && MathF.Abs(y - last.Y) <= StrideRise * (missed + 1))
            {
                last = new Vector3(x, y, z);
                length = d;
                missed = 0;
            }
            else if (++missed > 1) break;
        }
        return (length, last);
    }

    // ---- talking

    readonly object _talkGate = new();
    CharacterId _talkBy, _talkTo;
    bool _talkAsked, _talkKnown, _talkYes;
    DialogueSystem? _dialogue;

    /// <summary>Asks whether <paramref name="to"/> has something to say to <paramref name="by"/> (host thread).</summary>
    public void AskTalk(CharacterId by, CharacterId to)
    {
        lock (_talkGate)
        {
            if (_talkBy != by || _talkTo != to) { (_talkBy, _talkTo) = (by, to); _talkKnown = _talkYes = false; }
            _talkAsked = true;
        }
    }

    /// <summary>The answer about <paramref name="to"/>, null while there is none (host thread).</summary>
    public bool? Talks(CharacterId to)
    {
        lock (_talkGate) return _talkKnown && _talkTo == to ? _talkYes : null;
    }

    void AnswerTalk(World world)
    {
        CharacterId by, to;
        lock (_talkGate)
        {
            // a new question at once, the same one again a few times a second
            if (!_talkAsked || _talkKnown && world.Tick % 10 != 0) return;
            _talkAsked = false;
            (by, to) = (_talkBy, _talkTo);
        }
        _dialogue ??= world.SystemOf<DialogueSystem>();
        bool yes = _dialogue is not null && world.Characters.TryResolveNext(to, out int slot) && _dialogue.CanTalk(world, slot, by);
        lock (_talkGate)
            if (_talkTo == to && _talkBy == by) (_talkKnown, _talkYes) = (true, yes);
    }

    // ---- weapons

    readonly ConcurrentQueue<string> _notes = new();
    readonly Dictionary<CharacterId, string> _stowed = new();   // the record of the back weapon put away last
    (CharacterId Who, long At, bool Stow, string Name)? _changing;

    /// <summary>A line for the player, or null (host thread).</summary>
    public string? TakeNote() => _notes.TryDequeue(out var note) ? note : null;

    /// <summary>
    /// The game fights with the back weapon as long as there is one, so the belt weapon is used by putting the back one into the inventory, and
    /// the other way round: both as a right click in the inventory window does it (<see cref="QuickMoveItem"/>).
    /// </summary>
    void ChangeWeapon(World world, CharacterId who, int ask)
    {
        var table = world.Characters;
        if (_changing is not null || !table.TryResolveNext(who, out int slot) || table.Cold(slot) is not { Inventory: { } bag }) return;
        ItemInstance? back = null, belt = null, kept = null;
        int backAt = -1, keptAt = -1, index = -1;
        _stowed.TryGetValue(who, out var last);
        foreach (var item in bag.All())
        {
            index++;
            if (item.AttachSlot != (int)Meitou.Data.Characters.AttachSlot.Weapon) continue;
            if (item.Section == "back") { if (back is null) (back, backAt) = (item, index); }
            else if (item.Section == "hip") belt ??= item;
            else if (item.Section is "main" or "backpack_content")
            {
                // the one put away before, else the biggest
                bool better = kept is null || item.Record == last && kept.Record != last
                    || (item.Record == last) == (kept.Record == last) && item.Width * item.Height > kept.Width * kept.Height;
                if (better) (kept, keptAt) = (item, index);
            }
        }
        bool toBelt = ask == 3 || ask == 1 && back is not null;
        if (toBelt)
        {
            if (belt is null) { Say("no weapon on the belt"); return; }
            if (back is null) { Say("already using " + belt.Name); return; }
            _stowed[who] = back.Record;
            Move(back, backAt, belt.Name);
        }
        else
        {
            if (back is not null) { Say("already using " + back.Name); return; }
            if (kept is null) { Say("no other weapon in the inventory"); return; }
            Move(kept, keptAt, kept.Name);
        }

        void Say(string text) { _notes.Enqueue(text); Log("weapon: " + text); }
        void Move(ItemInstance item, int at, string then)
        {
            var token = new InventoryItemToken(at, item.Record, item.Section, item.X, item.Y, item.Quantity, item.Quality) { ModTag = item.ModTag, Tags = item.Tags };
            world.Defer(new QuickMoveItem(who, token, false, true) { Tick = world.Tick + 1 });
            _changing = (who, world.Tick + 3, toBelt, then);
        }
    }

    /// <summary>Whether the change went through, a moment after it was asked.</summary>
    void CheckWeapon(World world)
    {
        if (_changing is not { } c || world.Tick < c.At) return;
        _changing = null;
        if (!world.Characters.TryResolveNext(c.Who, out int slot) || world.Characters.Cold(slot) is not { Inventory: { } bag }) return;
        bool onBack = false;
        foreach (var item in bag.Items)
            if (item.Section == "back" && item.AttachSlot == (int)Meitou.Data.Characters.AttachSlot.Weapon) onBack = true;
        string text = onBack != c.Stow ? "weapon > " + c.Name : c.Stow ? "no room in the inventory for the back weapon" : "that weapon doesn't fit on the back";
        _notes.Enqueue(text);
        Log("weapon: " + text);
    }

    public bool TakePerfect(CharacterId who)
    {
        bool any = false;
        while (_perfects.TryDequeue(out var id)) any |= id == who;
        return any;
    }

    public int Defence(World world, in DefenceChoiceAsk ask)
    {
        if (!_guards.TryGetValue(ask.Defender, out var guard)) return ask.Technique;
        if (ask.Technique >= 0) _lastPick[ask.Defender] = ask.Technique;
        if (System.Threading.Interlocked.Increment(ref _asks) <= 5)
            Log($"defence ask: game pick {ask.Technique}, block {ask.BlockChance:0}%, perfect {guard.PerfectUntil >= ask.Tick}, dodge {guard.DodgeUntil >= ask.Tick}, holding {guard.Holding}");
        if (ask.Stumbling) return ask.Technique;   // breaking out of a stumble stays the game's

        if (guard.DodgeUntil >= ask.Tick)
        {
            int dodge = DodgeFor(ask.Defender, ask.Technique);
            if (dodge >= 0) return dodge;
        }
        if (guard.PerfectUntil >= ask.Tick && ask.BlockChance > 0)
        {
            int block = FacingBlock(ask.Defender, ask.Technique, ask.Direction);
            if (block >= 0) { _perfects.Enqueue(ask.Defender); return block; }
        }
        if (!guard.Hard) return ask.Technique;          // Assist: the game's own defence
        return guard.Holding ? ask.Technique : -1;      // Hard: the game's block roll only while held
    }

    /// <summary>The technique that shows the fighter's weapon moves: the game's pick now, else the last one it picked for this fighter.</summary>
    CombatTechnique? Like(CharacterId who, int gamePick)
    {
        var all = _techniques;
        if (all is null) return null;
        if (gamePick < 0 && _lastPick.TryGetValue(who, out int last)) gamePick = last;
        return gamePick >= 0 && gamePick < all.Count ? all[gamePick] : null;
    }

    bool SameMoves(CombatTechnique t, CombatTechnique? like) => like is null
        ? t.Animal < 9 && (t.Kinds & WeaponKinds.Unarmed) != 0
        : like.Animal >= 9 ? t.Animal == like.Animal : t.Animal < 9 && (t.Kinds & like.Kinds) != 0;

    /// <summary>A block of the weapon's moves facing the blow's side, the most likely one; -1 for none.</summary>
    int FacingBlock(CharacterId who, int gamePick, int direction)
    {
        var like = Like(who, gamePick);
        if (like is null || _techniques is null) return -1;
        return Best(_techniques, t => t.IsBlock && !t.IsDodge && t.AttackDirection1 == direction && SameMoves(t, like), like.IsProne);
    }

    /// <summary>A dodge of the same moves as the game's pick, the most likely one; -1 for none.</summary>
    int DodgeFor(CharacterId who, int gamePick)
    {
        var all = _techniques;
        if (all is null) return -1;
        var like = Like(who, gamePick);
        int best = Best(all, t => t.IsDodge && !t.IsStumbleDodge && SameMoves(t, like), like?.IsProne ?? false);
        if (best < 0 && like is not null && like.Animal < 9)
            best = Best(all, t => t.IsDodge && !t.IsStumbleDodge && t.Animal < 9 && (t.Kinds & WeaponKinds.Unarmed) != 0, like.IsProne);
        return best;
    }

    /// <summary>The kind of the weapon the character fights with, drawn or not; null when it has no fighter (or is an animal).</summary>
    static WeaponKinds? WeaponOf(World world, CharacterId who)
    {
        var table = world.Characters;
        return table.TryResolveNext(who, out int slot) && table.Cold(slot)?.Fighter is { IsAnimal: false } f
            ? f.Unarmed ? WeaponKinds.Unarmed : f.Kind : null;
    }

    /// <summary>
    /// An attack of the weapon in use for an air swing (the most likely standing one); -1 for none. Up to 0.3.3 it went by the last block or dodge
    /// the game had picked, which after a fight could be one with no swing beside it.
    /// </summary>
    int AirTechnique(CharacterId who, WeaponKinds? kind)
    {
        var all = _techniques;
        if (all is null) return -1;
        if (kind is { } k)
        {
            int own = Best(all, t => !t.IsBlock && !t.IsDodge && !t.IsStumbleDodge && t.Animal < 9 && (t.Kinds & k) != 0, false);
            if (own >= 0) return own;
        }
        var like = Like(who, -1);
        return Best(all, t => !t.IsBlock && !t.IsDodge && !t.IsStumbleDodge && SameMoves(t, like), false);
    }

    static int Best(IReadOnlyList<CombatTechnique> all, Func<CombatTechnique, bool> fits, bool prone)
    {
        int best = -1;
        float chance = float.MinValue;
        for (int i = 0; i < all.Count; i++)
        {
            var t = all[i];
            if (t.Disabled || t.IsProne != prone || !fits(t)) continue;
            if (t.Chance > chance) { chance = t.Chance; best = i; }
        }
        return best;
    }

    /// <summary>The air swing a character plays now (animation only), or null.</summary>
    public CombatMove? AirMove(World world, CharacterId id, long tick)
    {
        if (_swings.Count == 0 || !_swings.TryGetValue(id, out var s) || _techniques is null) return null;
        if (tick < s.Start || tick > s.End) return null;
        float progress = s.End > s.Start ? (tick - s.Start) / (float)(s.End - s.Start) : 1;
        return new CombatMove(_techniques[s.Technique], Math.Clamp(progress, 0, 1));
    }
}

/// <summary>
/// Keeps the controlled character's weapon in its hand for a while after an attack press (<see cref="GuardCommand.Draw"/>): out of a fight the game
/// sheathes it every tick, so this puts it back right after the combat step and before the animation reads it. Only while the character stands,
/// walks or follows; in a fight, at work, down, carried or swimming the game decides.
/// </summary>
sealed class DrawSystem : ITickSystem
{
    // written in Inputs (serial), read in Act (parallel)
    readonly Dictionary<CharacterId, long> _until = new();

    public void Inputs(World world, IReadOnlyList<SimCommand> commands)
    {
        foreach (var command in commands)
        {
            if (command is not GuardCommand { Kind: GuardCommand.Draw } g) continue;
            if (g.Flag && g.Seconds > 0) _until[g.Who] = world.Tick + (long)MathF.Ceiling(g.Seconds / Math.Max(world.TickSeconds, 1e-4f));
            else _until.Remove(g.Who);
        }
        if (_until.Count == 0) return;
        List<CharacterId>? done = null;
        foreach (var (id, until) in _until)
            if (world.Tick > until) (done ??= new()).Add(id);
        if (done is not null) foreach (var id in done) _until.Remove(id);
    }

    public void Act(World world, Partition part, EffectBuffer effects)
    {
        if (_until.Count == 0) return;
        var table = world.Characters;
        foreach (var id in _until.Keys)
        {
            if (!table.TryResolveNext(id, out int slot) || slot < part.Start || slot >= part.End) continue;
            if (table.Cold(slot) is not { } cold || cold.InCombat || cold.DrawnWeapon != WeaponKinds.None) continue;
            if (cold.Fighter is not { IsAnimal: false, Unarmed: false, Weapon: { } weapon }) continue;
            if (cold.Medical is not { Incapacitated: false } || !cold.CarriedBy.IsNone || cold.InSomething != Meitou.Simulation.Locks.HeldState.None) continue;
            if (cold.WaterState == 3) continue;
            if ((CharacterTask)table.Next[slot].Task is not (CharacterTask.Idle or CharacterTask.GoTo or CharacterTask.Follow or CharacterTask.Attack)) continue;
            // as the game's own CombatSystem.MeleeDrawn
            var kind = HandHold.OfCategory(weapon.Data.AnimationCategory).Weapon;
            cold.DrawnWeapon = kind == WeaponKinds.OneHanded ? kind | WeaponKinds.MeleeMark : kind;
        }
    }
}
