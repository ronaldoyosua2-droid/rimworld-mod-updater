using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Text.RegularExpressions;
using HarmonyLib;
using RimWorld;
using UnityEngine;
using Verse;

namespace ModSyncCalendar
{
    /// <summary>Per-save year offset (real year − game year). Stored in the save.</summary>
    public class GameComponent_ModSyncCalendar : GameComponent
    {
        public const int Unset = int.MinValue;
        public int yearOffset = Unset;

        public GameComponent_ModSyncCalendar(Game game)
        {
        }

        public static int CurrentGameYear()
        {
            return GenDate.Year(Find.TickManager.TicksAbs, 0f);
        }

        /// <summary>First time: first colony year = this real year − years already played.</summary>
        public void Seed()
        {
            if (yearOffset != Unset) return;
            try
            {
                yearOffset = DateTime.Now.Year - CurrentGameYear();
            }
            catch (Exception)
            {
            }
        }

        public override void LoadedGame() => Seed();

        public override void StartedNewGame() => Seed();

        public override void FinalizeInit() => Seed();

        public override void ExposeData()
        {
            base.ExposeData();
            Scribe_Values.Look(ref yearOffset, "modsyncYearOffset", Unset);
        }

        /// <summary>Offset for the loaded game, or null (main menu / not ready).</summary>
        public static int? Offset
        {
            get
            {
                try
                {
                    if (Current.Game == null) return null;
                    var c = Current.Game.GetComponent<GameComponent_ModSyncCalendar>();
                    if (c == null) return null;
                    if (c.yearOffset == Unset && Find.TickManager != null) c.Seed();
                    return c.yearOffset == Unset ? (int?)null : c.yearOffset;
                }
                catch (Exception)
                {
                    return null;
                }
            }
        }
    }

    /// <summary>Rewrites "14th of Septober, 5505" into "4th of September, 2026".</summary>
    public static class DateText
    {
        public static readonly string[] Months =
        {
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        };

        private static Regex full;
        private static Regex shortForm;
        private static Dictionary<string, int> quadrumIndex;
        private static bool failed;

        private static string Ordinal(int n)
        {
            try
            {
                return Find.ActiveLanguageWorker.OrdinalNumber(n);
            }
            catch (Exception)
            {
                int m = n % 100;
                string suf = (m >= 11 && m <= 13) ? "th" : (n % 10 == 1 ? "st" : n % 10 == 2 ? "nd" : n % 10 == 3 ? "rd" : "th");
                return n + suf;
            }
        }

        private static void Build()
        {
            quadrumIndex = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
            var labels = new List<string>();
            var shorts = new List<string>();
            Quadrum[] qs = { Quadrum.Aprimay, Quadrum.Jugust, Quadrum.Septober, Quadrum.Decembary };
            for (int i = 0; i < qs.Length; i++)
            {
                AddLabel(qs[i].Label(), i, labels);
                AddLabel(qs[i].ToString(), i, labels);
                try
                {
                    // LabelShort may not exist in every version → reflection
                    MethodInfo ls = typeof(QuadrumUtility).GetMethod("LabelShort", BindingFlags.Public | BindingFlags.Static);
                    if (ls != null) AddLabel(ls.Invoke(null, new object[] { qs[i] }) as string, i, shorts);
                }
                catch (Exception)
                {
                }
            }
            string alt = string.Join("|", labels.Select(Regex.Escape).ToArray());
            // "14th of Septober, 5505"  /  "14th of Septober"
            full = new Regex(@"(\d{1,2})(?:st|nd|rd|th)? of (" + alt + @")(?:,? (\d{3,5}))?", RegexOptions.IgnoreCase);
            if (shorts.Count > 0)
            {
                string salt = string.Join("|", shorts.Select(Regex.Escape).ToArray());
                // "14 Sep 5505"
                shortForm = new Regex(@"\b(\d{1,2}) (" + salt + @")\b(?:,? (\d{3,5}))?");
            }
        }

        private static void AddLabel(string s, int i, List<string> list)
        {
            if (string.IsNullOrEmpty(s) || quadrumIndex.ContainsKey(s)) return;
            quadrumIndex[s] = i;
            list.Add(s);
        }

        /// <summary>Day of quadrum (1..15) + quadrum → (month 0..11, day 1..5).</summary>
        private static void ToMonth(int dayOfQuadrum, int quadrum, out int month, out int day)
        {
            int dayOfYear = quadrum * 15 + Mathf.Clamp(dayOfQuadrum, 1, 15) - 1; // 0..59
            month = dayOfYear / 5;
            day = dayOfYear % 5 + 1;
        }

        private static string Year(string y, int offset)
        {
            int n;
            return int.TryParse(y, out n) ? (n + offset).ToString() : y;
        }

        public static string Rewrite(string s)
        {
            if (failed || string.IsNullOrEmpty(s)) return s;
            try
            {
                int? off = GameComponent_ModSyncCalendar.Offset;
                if (off == null) return s;
                if (full == null) Build();
                int offset = off.Value;
                string r = full.Replace(s, m =>
                {
                    int q;
                    if (!quadrumIndex.TryGetValue(m.Groups[2].Value, out q)) return m.Value;
                    ToMonth(int.Parse(m.Groups[1].Value), q, out int month, out int day);
                    string text = Ordinal(day) + " of " + Months[month];
                    if (m.Groups[3].Success) text += ", " + Year(m.Groups[3].Value, offset);
                    return text;
                });
                if (shortForm != null)
                {
                    r = shortForm.Replace(r, m =>
                    {
                        int q;
                        if (!quadrumIndex.TryGetValue(m.Groups[2].Value, out q)) return m.Value;
                        ToMonth(int.Parse(m.Groups[1].Value), q, out int month, out int day);
                        string text = day + " " + Months[month].Substring(0, 3);
                        if (m.Groups[3].Success) text += " " + Year(m.Groups[3].Value, offset);
                        return text;
                    });
                }
                return r;
            }
            catch (Exception e)
            {
                failed = true;
                Log.Warning("[ModSync Calendar] date rewrite disabled: " + e);
                return s;
            }
        }
    }

    public static class Patches
    {
        public static void StringPostfix(ref string __result)
        {
            __result = DateText.Rewrite(__result);
        }

        public static void TaggedPostfix(ref TaggedString __result)
        {
            string s = __result.RawText;
            string r = DateText.Rewrite(s);
            if (!ReferenceEquals(r, s) && r != s) __result = new TaggedString(r);
        }
    }

    public class ModSyncCalendarMod : Mod
    {
        public ModSyncCalendarMod(ModContentPack content) : base(content)
        {
            try
            {
                var harmony = new Harmony("ronald.modsync.calendar");
                int n = 0;
                n += PatchStrings(harmony, typeof(GenDate), BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static);
                n += PatchStrings(harmony, typeof(Pawn_AgeTracker), BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance);
                Log.Message("[ModSync Calendar] " + n + " date methods patched");
            }
            catch (Exception e)
            {
                Log.Warning("[ModSync Calendar] patching failed: " + e);
            }
        }

        /// <summary>Postfix every method of [type] that returns a string / TaggedString (date texts).</summary>
        private static int PatchStrings(Harmony harmony, Type type, BindingFlags flags)
        {
            var str = new HarmonyMethod(typeof(Patches).GetMethod(nameof(Patches.StringPostfix)));
            var tagged = new HarmonyMethod(typeof(Patches).GetMethod(nameof(Patches.TaggedPostfix)));
            int n = 0;
            foreach (MethodInfo m in type.GetMethods(flags | BindingFlags.DeclaredOnly))
            {
                if (m.IsGenericMethodDefinition || m.IsAbstract) continue;
                if (m.ReturnType != typeof(string) && m.ReturnType != typeof(TaggedString)) continue;
                if (m.Name == "ToString" || m.Name.StartsWith("ToStringTicks", StringComparison.Ordinal)) continue;
                try
                {
                    harmony.Patch(m, postfix: m.ReturnType == typeof(string) ? str : tagged);
                    n++;
                }
                catch (Exception e)
                {
                    Log.Warning("[ModSync Calendar] could not patch " + type.Name + "." + m.Name + ": " + e.Message);
                }
            }
            return n;
        }

        public override string SettingsCategory() => "ModSync Calendar";

        public override void DoSettingsWindowContents(Rect inRect)
        {
            var l = new Listing_Standard();
            l.Begin(inRect);
            GameComponent_ModSyncCalendar c = Current.Game?.GetComponent<GameComponent_ModSyncCalendar>();
            if (c == null || Find.TickManager == null)
            {
                l.Label("Load a save first. The start year is stored per colony (per save).");
            }
            else
            {
                c.Seed();
                int gameYear = GameComponent_ModSyncCalendar.CurrentGameYear();
                int yearsPlayed = Find.TickManager.TicksGame / GenDate.TicksPerYear;
                int start = gameYear - yearsPlayed + c.yearOffset;
                l.Label("This colony started in: " + start);
                l.Label("Current year shown: " + (gameYear + c.yearOffset) + "   (12 months × 5 days)");
                Rect row = l.GetRect(32f);
                if (Widgets.ButtonText(new Rect(row.x, row.y, 60f, 30f), "−10")) c.yearOffset -= 10;
                if (Widgets.ButtonText(new Rect(row.x + 66f, row.y, 60f, 30f), "−1")) c.yearOffset -= 1;
                if (Widgets.ButtonText(new Rect(row.x + 132f, row.y, 60f, 30f), "+1")) c.yearOffset += 1;
                if (Widgets.ButtonText(new Rect(row.x + 198f, row.y, 60f, 30f), "+10")) c.yearOffset += 10;
                if (Widgets.ButtonText(new Rect(row.x + 280f, row.y, 160f, 30f), "Reset to auto"))
                {
                    c.yearOffset = GameComponent_ModSyncCalendar.Unset;
                    c.Seed();
                }
                l.Gap();
                l.Label("Saved with the colony the next time you save.");
            }
            l.End();
        }
    }
}
