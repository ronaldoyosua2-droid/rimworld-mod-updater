using System;
using System.Reflection;
using HarmonyLib;
using RimWorld;
using UnityEngine;
using Verse;

namespace WorkLeftLabel
{
    /// <summary>Adds progress + work left to a construction frame's label.</summary>
    [StaticConstructorOnStartup]
    public static class WorkLeftLabelMod
    {
        static WorkLeftLabelMod()
        {
            try
            {
                var harmony = new Harmony("ronald.workleftlabel");
                MethodInfo target = AccessTools.DeclaredPropertyGetter(typeof(Frame), "Label")
                    ?? AccessTools.PropertyGetter(typeof(Thing), "Label");
                harmony.Patch(target, postfix: new HarmonyMethod(typeof(WorkLeftLabelMod), nameof(Postfix)));
                Log.Message("[Work Left Label] patched " + target.DeclaringType.Name + ".Label");
            }
            catch (Exception e)
            {
                Log.Warning("[Work Left Label] could not patch: " + e);
            }
        }

        public static void Postfix(Thing __instance, ref string __result)
        {
            Frame f = __instance as Frame;
            if (f == null || string.IsNullOrEmpty(__result)) return;
            try
            {
                if (f.WorkToBuild <= 0f) return;
                int pct = Mathf.Clamp(Mathf.FloorToInt(f.PercentComplete * 100f), 0, 100);
                string extra = pct + "% · " + f.WorkLeft.ToStringWorkAmount() + " left";
                // "Wall (building)" → "Wall (building · 6% · 4,000 left)"
                __result = __result.EndsWith(")")
                    ? __result.Substring(0, __result.Length - 1) + " · " + extra + ")"
                    : __result + " (" + extra + ")";
            }
            catch (Exception)
            {
            }
        }
    }
}
