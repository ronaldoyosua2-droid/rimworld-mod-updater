// Direct Control (Meitou) — stage 1: WASD movement and a third / first person camera for KenshiDroid (MeitouClient).
// Written for MeitouClient v0.28.1 (udarmolota/MeitouClient, branch android). Not a copy of the RE_Kenshi plugin: a new mod on Meitou's API.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Numerics;
using System.Reflection;
using Meitou.Game.Host;
using Meitou.Game.Host.Cameras;
using Meitou.Game.Host.Input;
using Meitou.Modding;
using Meitou.Simulation;

namespace DirectControlMeitou;

/// <summary>The mod's settings (Settings → Mods → Direct Control).</summary>
public sealed class DcSettings
{
    [Setting("Third person: camera distance", Hint = "the starting distance; pinch / wheel zooms while playing", Min = 12, Max = 120, Step = 1)]
    public float Distance { get; set; } = 38;

    [Setting("Third person: look-at height", Hint = "18 = a character's height", Min = 4, Max = 40, Step = 1)]
    public float LookHeight { get; set; } = 15;

    [Setting("First person: eye height", Min = 10, Max = 24, Step = 0.5)]
    public float EyeHeight { get; set; } = 15.5f;

    [Setting("Move: point ahead of the character", Hint = "how far ahead each move order points (world units)", Min = 10, Max = 80, Step = 1)]
    public float StepAhead { get; set; } = 30;

    [Setting("Move: orders per second", Min = 2, Max = 10, Step = 1)]
    public int OrdersPerSecond { get; set; } = 5;

    [Setting("Camera smoothing", Hint = "0 = stuck to the character, higher = softer follow and turning", Min = 0, Max = 10, Step = 1)]
    public int Smoothing { get; set; } = 2;

    [Setting("Show notices", Hint = "a line at the top when Direct Control turns on or off")]
    public bool Notices { get; set; } = true;
}

public sealed class DirectControlMod : IMod
{
    readonly DcSettings _s = new();
    readonly Stopwatch _clock = Stopwatch.StartNew();
    ModContext _c = null!;

    // set by the key presses (host thread), applied in the next frame
    volatile bool _toggleAsked, _viewAsked;

    bool _on, _firstPerson, _moving, _aimSet;
    CharacterId _controlled;
    float _yaw, _pitch;            // the view drawn (smoothed)
    float _yawGoal, _pitchGoal;    // where the player's turning wants it
    Vector3 _follow;               // the smoothed point the camera follows
    bool _followSet;
    double _lastFrame;
    float _dist = -1;              // the zoomed third person distance (kept while the game runs)
    float _distSetting = -1;       // the setting it last started from
    double _lastOrder;
    Vector2 _lastDir;
    bool _broken;

    static FieldInfo? _hostField;
    static MemberInfo? _sessionMember;
    static FieldInfo? _speedStepField, _speedShownField, _cameraSyncField;
    static MethodInfo? _applyCamera;
    object? _host;

    public void Initialize(ModContext c)
    {
        _c = c;
        c.AddSettings(_s);
        c.AddKeyAction("toggle", "Direct Control on/off", _ => _toggleAsked = true, Binding.Of(Key.V));
        c.AddKeyAction("view", "Direct Control: third / first person", _ => _viewAsked = true, Binding.Of(Key.X));
        c.AddFrame(OnFrame);
        c.Log("loaded: V = on/off, X = third/first person, move keys = walk");
    }

    void OnFrame(ModFrame f)
    {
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
            if (_on)
            {
                _firstPerson = !_firstPerson;
                Notice(f, _firstPerson ? "first person" : "third person");
            }
        }
        if (!_on) return;

        // the character on the HUD; another one picked = control that one instead
        if (f.Shown is not { } shown) { TurnOff(f, rig, "off (no character selected)"); return; }
        if (shown != _controlled) { StopMoving(f); _controlled = shown; _aimSet = false; _followSet = false; }

        var now = Find(f.Snapshot, shown);
        if (now is null) return;
        var before = Find(f.PreviousSnapshot, shown);
        var pos = before is null ? now.Position : Vector3.Lerp(before.Position, now.Position, Math.Clamp(f.Alpha, 0, 1));

        double t = _clock.Elapsed.TotalSeconds;
        float dt = (float)Math.Clamp(t - _lastFrame, 0, 0.1);
        _lastFrame = t;
        // smoothing time constant: 0 = none, 5 = 0.15 s, 10 = 0.3 s
        float tau = _s.Smoothing * 0.03f;
        float k = tau <= 0 ? 1 : 1 - MathF.Exp(-dt / tau);

        // the view: the player turns it (rotate keys / drag turn the free camera); we keep our own goal from those turns
        // and ease the drawn view toward it, so turning stays smooth even though the camera is placed every frame
        if (!_aimSet)
        {
            _yaw = _yawGoal = Wrap(now.Yaw + MathF.PI);   // behind the character, looking the way it faces
            _pitch = _pitchGoal = 0.22f;
            _follow = pos;
            _followSet = true;
            _aimSet = true;
        }
        else if (rig.IsFree)
        {
            // what the camera turned since we last placed it = the player's turn input this frame
            _yawGoal = Wrap(_yawGoal + Wrap(rig.Free.Yaw - _yaw));
            _pitchGoal = Math.Clamp(_pitchGoal + (rig.Free.Pitch - _pitch), -1.2f, 1.45f);
        }
        Zoom(rig);
        _yaw = Wrap(_yaw + Wrap(_yawGoal - _yaw) * k);
        _pitch += (_pitchGoal - _pitch) * k;
        if (!_followSet) { _follow = pos; _followSet = true; }
        _follow = Vector3.Lerp(_follow, pos, k);
        PlaceCamera(rig, _follow);

        if (!f.Paused) Steer(f, session, shown, now.Position);
    }

    void TurnOn(ModFrame f, CameraRig rig)
    {
        if (f.Shown is not { } shown) { Notice(f, "select a character first", true); return; }
        _controlled = shown;
        _aimSet = false;
        _followSet = false;
        _lastFrame = _clock.Elapsed.TotalSeconds;
        _on = true;
        if (!rig.IsFree) rig.TakeOver(rig.Current, false);
        Notice(f, "ON (" + (_firstPerson ? "first" : "third") + " person)");
        _c.Log("on");
    }

    void TurnOff(ModFrame f, CameraRig rig, string why)
    {
        StopMoving(f);
        _on = false;
        // back to the strategy camera, its pivot where the view meets the ground
        if (rig.IsFree) rig.TakeOver(rig.Current, true);
        Notice(f, why);
        _c.Log(why);
    }

    /// <summary>
    /// Pinch / wheel: the free camera turns wheel notches into its fly speed steps; we take those steps as zoom and reset them.
    /// Zooming in past the nearest distance goes to first person, zooming out of first person comes back.
    /// </summary>
    void Zoom(CameraRig rig)
    {
        if (_distSetting != _s.Distance) { _distSetting = _s.Distance; _dist = _s.Distance; }
        if (!rig.IsFree) return;
        try
        {
            const BindingFlags priv = BindingFlags.Instance | BindingFlags.NonPublic;
            _speedStepField ??= typeof(FreeCamera).GetField("_speedStep", priv);
            _speedShownField ??= typeof(FreeCamera).GetField("_speedShownLeft", priv);
            if (_speedStepField?.GetValue(rig.Free) is not int notches || notches == 0) return;
            _speedStepField.SetValue(rig.Free, 0);
            _speedShownField?.SetValue(rig.Free, 0f);   // no "speed" readout: it's a zoom here
            if (_firstPerson)
            {
                if (notches < 0) { _firstPerson = false; _dist = 12; }
                return;
            }
            const float near = 12, far = 120;
            if (notches > 0 && _dist <= near + 0.01f) { _firstPerson = true; return; }
            _dist = Math.Clamp(_dist * MathF.Pow(0.85f, notches), near, far);
        }
        catch (Exception e)
        {
            _c.Log("zoom unavailable: " + e.Message);
            _speedStepField = null;
        }
    }

    void PlaceCamera(CameraRig rig, Vector3 pos)
    {
        // CameraState conventions: yaw 0 looks along -Z; the eye is Target + (cos p sin y, sin p, cos p cos y) * Distance
        var back = new Vector3(MathF.Cos(_pitch) * MathF.Sin(_yaw), MathF.Sin(_pitch), MathF.Cos(_pitch) * MathF.Cos(_yaw));
        var forward = -back;
        Vector3 eye;
        float dist;
        if (_firstPerson)
        {
            var flat = new Vector3(forward.X, 0, forward.Z);
            if (flat.LengthSquared() > 1e-6f) flat = Vector3.Normalize(flat);
            eye = pos + new Vector3(0, _s.EyeHeight, 0) + flat * 1.5f;
            dist = 20;
        }
        else
        {
            dist = _dist > 0 ? _dist : _s.Distance;
            eye = pos + new Vector3(0, _s.LookHeight, 0) + back * dist;
        }
        // keep the eye clear of the ground (and floors / map features under it), so the free camera's own guard never pushes it back and forth
        float ground = rig.EyeGroundAt(eye.X, eye.Z, eye.Y) + 2.5f;
        if (eye.Y < ground) eye.Y = ground;
        var state = new CameraState(eye, forward, Vector3.UnitY, eye + forward * dist, _yaw, _pitch, dist, true);
        rig.TakeOver(state, false);
        // the host set this frame's camera before mods ran: hand it ours now, or it is drawn a frame late and the view shakes
        ApplyNow(rig.Current);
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

    void Steer(ModFrame f, ClientSession session, CharacterId id, Vector3 at)
    {
        int ahead = (Held(f, session, InputAction.MoveForward) ? 1 : 0) - (Held(f, session, InputAction.MoveBack) ? 1 : 0);
        int side = (Held(f, session, InputAction.MoveRight) ? 1 : 0) - (Held(f, session, InputAction.MoveLeft) ? 1 : 0);
        if (ahead == 0 && side == 0) { StopMoving(f); return; }

        // the camera's forward and right on the ground
        var fwd = new Vector2(-MathF.Sin(_yaw), -MathF.Cos(_yaw));
        var right = new Vector2(-fwd.Y, fwd.X);
        var dir = Vector2.Normalize(fwd * ahead + right * side);

        double t = _clock.Elapsed.TotalSeconds;
        bool turned = !_moving || Vector2.Dot(dir, _lastDir) < 0.94f;   // about 20 degrees
        if (!turned && t - _lastOrder < 1.0 / Math.Max(1, _s.OrdersPerSecond)) return;

        var target = at + new Vector3(dir.X, 0, dir.Y) * _s.StepAhead;
        _c.Enqueue(new MoveOrder(new List<CharacterId> { id }, target) { Tick = f.Tick });
        _lastOrder = t;
        _lastDir = dir;
        _moving = true;
    }

    void StopMoving(ModFrame f)
    {
        if (!_moving) return;
        _moving = false;
        _c.Enqueue(new StopCommand(new List<CharacterId> { _controlled }) { Tick = f.Tick });
    }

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
