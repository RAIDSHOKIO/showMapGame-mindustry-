package showmapgame;

import arc.graphics.Color;
import arc.graphics.Gl;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.TextureRegion;
import arc.math.Mathf;
import arc.util.Time;
import arc.util.Tmp;
import mindustry.game.Team;
import mindustry.graphics.Pal;
import mindustry.graphics.g3d.PlanetRenderer.PlanetInterfaceRenderer;
import mindustry.type.Planet;
import mindustry.type.Sector;
import mindustry.ui.Fonts;
import mindustry.ui.dialogs.PlanetDialog;

import static mindustry.Vars.*;
import static mindustry.graphics.g3d.PlanetRenderer.*;

/**
 * Planet map renderer that keeps every sector visible.
 *
 * Only the presentation changes: locked sectors get a dim outline and an icon,
 * but the vanilla selection/launch rules are untouched.
 */
public class RevealRenderer implements PlanetInterfaceRenderer{
    /** Opacity (0-1) applied to sectors the player has not opened/visited yet. Controlled by the map slider. */
    public static float unvisitedOpacity = 0.25f;

    private static final Color fillColor = new Color();
    private final PlanetDialog dialog;

    public RevealRenderer(PlanetDialog dialog){
        this.dialog = dialog;
    }

    /** @return whether the player already owns, visited or unlocked this sector. */
    public boolean isOpened(Sector sec){
        if(sec.hasBase() || sec.save != null || sec.info.wasCaptured || sec.info.attempts > 0){
            return true;
        }

        if(sec.preset != null){
            if(!sec.preset.requireUnlock || sec.preset.alwaysUnlocked || sec.preset.unlocked()){
                return true;
            }
            return false;
        }

        return sec.planet.generator != null && sec.planet.generator.allowLanding(sec) && !sec.isShielded();
    }

    public float visibilityOf(Sector sec){
        return isOpened(sec) ? 1f : Mathf.clamp(unvisitedOpacity, 0f, 1f);
    }

    @Override
    public void renderSectors(Planet planet){
        float alpha = dialog.state.uiAlpha;

        if(alpha > 0.01f){
            for(Sector sec : planet.sectors){
                if(sec == dialog.selected) continue;

                float visibility = visibilityOf(sec);

                if(visibility < 0.999f){
                    //Fade the terrain of unexplored sectors along with their outlines.
                    dialog.planets.fill(sec, fillColor.set(Color.black).a((1f - visibility) * 0.55f * alpha), -0.001f);
                }
                if(visibility <= 0.001f) continue;

                Color color = sectorColor(sec);
                if(color != null){
                    Color dest = Tmp.c1.set(color).mul(0.8f).a(alpha * visibility);
                    if(!sec.isCaptured() && sec.preset != null && sec.preset.showHidden){
                        dialog.planets.drawSpecialSelection(sec, dest, 0.026f, -0.001f);
                    }else{
                        dialog.planets.drawSelection(sec, dest, 0.026f, -0.001f);
                    }
                }else{
                    //Locked sector: still show its border so the whole map is readable.
                    dialog.planets.drawSelection(sec, Tmp.c1.set(Color.gray).a(0.45f * alpha * visibility), 0.018f, -0.001f);
                }
            }
        }

        Sector current = state.getSector() != null && state.getSector().isBeingPlayed() && state.getSector().planet == dialog.state.planet ? state.getSector() : null;
        if(current != null){
            dialog.planets.fill(current, hoverColor.write(Tmp.c1).mulA(alpha), -0.001f);
        }

        if(dialog.hovered != null){
            dialog.planets.fill(dialog.hovered, hoverColor.write(Tmp.c1).mulA(alpha), -0.003f);
            dialog.planets.drawBorders(dialog.hovered, borderColor, alpha);
        }

        if(dialog.selected != null){
            dialog.planets.drawSelection(dialog.selected, alpha);
            dialog.planets.drawBorders(dialog.selected, borderColor, alpha);
        }

        dialog.planets.batch.flush(Gl.triangles);
    }

    private Color sectorColor(Sector sec){
        if(sec.hasBase()){
            return Tmp.c2.set(Team.sharded.color).lerp(Team.crux.color, sec.hasEnemyBase() ? 0.5f : 0f);
        }

        if(sec.preset != null && sec.preset.requireUnlock){
            if(sec.preset.alwaysUnlocked || sec.preset.unlocked()){
                return Tmp.c2.set(Team.derelict.color).lerp(Color.white, Mathf.absin(Time.time, 10f, 1f));
            }
            return null;
        }

        if(sec.hasEnemyBase()) return Team.crux.color;

        if(sec.planet.generator != null && sec.planet.generator.allowLanding(sec) && !sec.isShielded()){
            return Color.gray;
        }

        return null;
    }

    @Override
    public void renderOverProjections(Planet planet){
        dialog.renderOverProjections(planet);
    }

    @Override
    public void renderProjections(Planet planet){
        float iw = 64f / 4f;
        float alpha = dialog.state.uiAlpha;

        for(Sector sec : planet.sectors){
            if(sec == dialog.hovered) continue;

            float visibility = sec == dialog.selected ? 1f : visibilityOf(sec);
            if(visibility <= 0.001f) continue;

            TextureRegion icon = iconFor(sec);
            if(icon != null){
                float iconAlpha = alpha * visibility;
                dialog.planets.drawPlane(sec, () -> {
                    Draw.color(sec.isAttacked() ? Team.sharded.color : Color.white, iconAlpha);
                    Draw.rect(icon, 0, 0, iw, iw * icon.height / icon.width);
                });
            }
        }

        Draw.reset();

        if(dialog.hovered != null && alpha > 0.01f){
            Sector h = dialog.hovered;
            dialog.planets.drawPlane(h, () -> {
                Draw.color(h.isAttacked() ? Pal.remove : Color.white, Pal.accent, Mathf.absin(5f, 1f));
                Draw.alpha(alpha);

                TextureRegion icon = iconFor(h);
                if(icon != null){
                    Draw.rect(icon, 0, 0, iw, iw * icon.height / icon.width);
                }

                Draw.reset();
            });
        }

        Draw.reset();
    }

    private TextureRegion iconFor(Sector sec){
        if(sec.tile.corners.length == 0) return null;
        if(sec.isAttacked()) return Fonts.getLargeIcon("warning");

        TextureRegion preficon = sec.icon();

        if(sec.preset != null){
            if(sec.preset.requireUnlock && sec.preset.locked() && !sec.hasBase()){
                return Fonts.getLargeIcon("lock");
            }
            if(preficon != null) return preficon;
            if(sec.preset.uiIcon != null && sec.preset.uiIcon.found()) return sec.preset.uiIcon;
        }else{
            if(preficon != null) return preficon;
            if(sec.hasEnemyBase()) return Fonts.getLargeIcon("warning");
        }

        if(preficon != null) return preficon;
        return Fonts.getLargeIcon("terrain");
    }
}
