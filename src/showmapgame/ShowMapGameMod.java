package showmapgame;

import arc.Core;
import arc.Events;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.scene.Element;
import arc.scene.event.ClickListener;
import arc.scene.event.ElementGestureListener;
import arc.scene.event.InputEvent;
import arc.scene.ui.ImageButton;
import arc.scene.ui.Label;
import arc.scene.ui.Slider;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import arc.util.Log;
import mindustry.game.EventType.Trigger;
import mindustry.gen.Icon;
import mindustry.mod.Mod;
import mindustry.type.Sector;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.PlanetDialog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static mindustry.Vars.*;

/**
 * Show Map Game.
 *
 * - Keeps every sector of a planet visible on the campaign map.
 * - Lets locked sectors be selected for viewing only (the vanilla launch
 *   button stays locked because normal selection/launch checks are untouched).
 * - Adds a map button to the sector panel that opens a read-only preview
 *   of the sector's full terrain map.
 */
public class ShowMapGameMod extends Mod{
    private static Field mainViewField;
    private static Method canSelectMethod;

    private static final String OPACITY_SETTING = "showmapgame.unexploredOpacity";

    private static Element attachedMainView;
    private static ImageButton mapButton;
    private static PlanetDialog rendererDialog;
    private static RevealRenderer renderer;

    private static Table opacityPanel;
    private static Slider opacitySlider;
    private static Label opacityValue;

    @Override
    public void init(){
        if(headless) return;

        RevealRenderer.unvisitedOpacity = Mathf.clamp(Core.settings.getFloat(OPACITY_SETTING, 0.25f), 0f, 1f);

        try{
            mainViewField = PlanetDialog.class.getDeclaredField("mainView");
            mainViewField.setAccessible(true);

            canSelectMethod = PlanetDialog.class.getDeclaredMethod("canSelect", Sector.class);
            canSelectMethod.setAccessible(true);
        }catch(Throwable e){
            Log.err("Show Map Game: failed to hook PlanetDialog.", e);
            return;
        }

        Events.run(Trigger.update, ShowMapGameMod::update);
        Log.info("Show Map Game loaded.");
    }

    private static void update(){
        if(ui == null || ui.planet == null) return;
        if(SectorWorldPreview.isActive()) return;

        PlanetDialog dialog = ui.planet;
        ensureRenderer(dialog);
        ensureMainViewListener(dialog);
        ensureOpacityPanel(dialog);
        ensureMapButton(dialog);
    }

    private static void ensureOpacityPanel(PlanetDialog dialog){
        if(dialog.expandTable == null) return;

        if(opacityPanel == null){
            opacityPanel = new Table(Styles.black6);
            opacityPanel.margin(8f);

            opacityValue = new Label("", Styles.outlineLabel);

            opacitySlider = new Slider(0f, 1f, 0.05f, false, Styles.defaultSlider);
            opacitySlider.setValue(RevealRenderer.unvisitedOpacity);
            opacityValue.setText(Mathf.round(RevealRenderer.unvisitedOpacity * 100f) + "%");

            opacitySlider.moved(value -> {
                RevealRenderer.unvisitedOpacity = Mathf.clamp(value, 0f, 1f);
                opacityValue.setText(Mathf.round(RevealRenderer.unvisitedOpacity * 100f) + "%");
                Core.settings.put(OPACITY_SETTING, RevealRenderer.unvisitedOpacity);
            });

            opacityPanel.add(Core.bundle.get("showmapgame.opacity", "Unopened sectors"))
                .style(Styles.outlineLabel).left().growX();
            opacityPanel.add(opacityValue).right().padLeft(6f);
            opacityPanel.row();
            opacityPanel.add(opacitySlider).colspan(2).growX().height(40f).padTop(4f);
        }

        opacityPanel.visible(() -> dialog.mode == PlanetDialog.Mode.look);

        if(opacityPanel.parent != dialog.expandTable){
            Table c = dialog.expandTable;
            c.top().right();
            c.add(opacityPanel).width(290f).padTop(8f).row();
        }
    }

    private static void ensureRenderer(PlanetDialog dialog){
        if(renderer == null || rendererDialog != dialog){
            renderer = new RevealRenderer(dialog);
            rendererDialog = dialog;
        }

        if(dialog.state != null && dialog.state.renderer != renderer){
            dialog.state.renderer = renderer;
        }
    }

    private static void ensureMainViewListener(PlanetDialog dialog){
        try{
            Element mainView = (Element)mainViewField.get(dialog);
            if(mainView == null || mainView == attachedMainView) return;

            attachedMainView = mainView;

            // Extra gesture listener: vanilla still handles dragging/zooming/playing
            // normally, we only add viewing of locked sectors.
            mainView.addCaptureListener(new ElementGestureListener(){
                @Override
                public void tap(InputEvent event, float x, float y, int count, KeyCode button){
                    if(button != KeyCode.mouseLeft) return;
                    if(dialog != ui.planet || !dialog.isShown()) return;
                    if(dialog.mode != PlanetDialog.Mode.look) return;
                    if(dialog.newPresets.size > 0 || PlanetDialog.debugSelect) return;

                    Sector hovered = dialog.hovered;
                    if(hovered == null || hovered.hasBase() || hovered.planet.generator == null) return;
                    if(canSelect(dialog, hovered)) return;
                    // These sectors show a launch button even without canSelect();
                    // leave them to vanilla so this mod cannot unlock gameplay.
                    if(hovered.preset != null && hovered.preset.alwaysUnlocked) return;

                    // Make this non-selectable sector viewable. Vanilla's tap
                    // listener runs after this one; clearing hovered prevents it
                    // from trying to select/play the sector, while the non-null
                    // selected field still makes it rebuild the panel.
                    dialog.selected = hovered;
                    dialog.hovered = null;
                }
            });
        }catch(Throwable e){
            Log.err("Show Map Game: failed to attach planet listener.", e);
        }
    }

    private static void ensureMapButton(PlanetDialog dialog){
        if(!dialog.isShown() || dialog.mode != PlanetDialog.Mode.look) return;
        if(dialog.selected == null || dialog.sectorTop == null || !dialog.sectorTop.visible) return;

        Table panel = dialog.sectorTop;
        if(panel.getChildren().isEmpty()) return;

        Element first = panel.getChildren().first();
        if(!(first instanceof Table) || first.parent != panel) return;

        Table title = (Table)first;

        if(mapButton == null){
            mapButton = new ImageButton(Icon.mapSmall, Styles.clearNonei);
            mapButton.addListener(new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    if(ui != null && ui.planet != null && ui.planet.selected != null){
                        Sector sector = ui.planet.selected;
                        if(state.isGame()){
                            //Cannot unload an active campaign world here; keep the flat preview available.
                            SectorMapPreview.show(sector);
                        }else{
                            SectorWorldPreview.show(sector);
                        }
                    }
                }
            });
        }

        if(mapButton.parent != title){
            float cx = panel.getX(Align.center);
            float cy = panel.getY(Align.center);

            title.add(mapButton).size(40f).padLeft(4f)
                .tooltip(Core.bundle.get("showmapgame.viewmap", "View map"));

            panel.pack();
            panel.setPosition(cx, cy, Align.center);
            panel.act(0f);
        }
    }

    private static boolean canSelect(PlanetDialog dialog, Sector sector){
        try{
            return (Boolean)canSelectMethod.invoke(dialog, sector);
        }catch(Throwable e){
            //On failure, do not change vanilla behavior.
            Log.err("Show Map Game: canSelect check failed.", e);
            return true;
        }
    }
}
