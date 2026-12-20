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
    [Setting("Third person: camera distance", Min = 12, Max = 120, Step = 1)]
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
    public int Smoothing { get; set; } = 5;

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
    double _lastOrder;
    Vector2 _lastDir;
    bool _broken;

    static FieldInfo? _hostField;
    static MemberInfo? _sessionMember;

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
            dist = _s.Distance;
            eye = pos + new Vector3(0, _s.LookHeight, 0) + back * dist;
        }
        var state = new CameraState(eye, forward, Vector3.UnitY, eye + forward * dist, _yaw, _pitch, dist, true);
        rig.TakeOver(state, false);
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
