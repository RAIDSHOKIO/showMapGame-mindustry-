package showmapgame;

import arc.Core;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.ui.Dialog;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import mindustry.core.GameState.State;
import mindustry.ctype.UnlockableContent;
import mindustry.game.Rules;
import mindustry.game.SectorInfo;
import mindustry.game.Schematic;
import mindustry.gen.Icon;
import mindustry.input.InputHandler;
import mindustry.type.Sector;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.world.Block;
import mindustry.type.ItemSeq;
import mindustry.world.WorldParams;

import static arc.Core.camera;
import static mindustry.Vars.*;

/**
 * Interactive world preview of a sector.
 *
 * The sector is generated into the game world and rendered with the normal
 * in-game renderer while the game logic is paused. The player can freely pan
 * and zoom the camera, so the preview looks like actually being in the sector.
 * Locked sectors stay read-only: no logic is run and sector metadata is
 * restored after the preview is closed.
 */
public class SectorWorldPreview{
    private static boolean opening;
    private static boolean active;
    private static boolean closing;

    private static Sector currentSector;
    private static SectorInfoSnapshot savedInfo;

    private static Dialog overlay;
    private static PreviewView view;

    private static InputHandler oldInput;
    private static PreviewInput previewInput;

    private static float oldRendererMinZoom;
    private static float oldMinZoomInGame, oldMaxZoomInGame;
    private static float oldTargetScale, oldCameraScale, oldCameraWidth, oldCameraHeight;
    private static final Vec2 oldCameraPos = new Vec2();

    private static boolean oldPlanetVisible;
    private static Touchable oldPlanetTouchable;
    private static Touchable oldHudTouchable;

    public static boolean isActive(){
        return active;
    }

    public static boolean isLoading(){
        return opening;
    }

    public static void show(Sector sector){
        if(sector == null || active || opening) return;

        if(sector.planet == null || (sector.planet.generator == null && (sector.preset == null || sector.preset.generator == null))){
            ui.showErrorMessage(Core.bundle.get("showmapgame.map.error", "Failed to generate map preview."));
            return;
        }

        opening = true;
        closing = false;

        BaseDialog loading = new BaseDialog(Core.bundle.format("showmapgame.map.title", sector.name()));
        loading.cont.add(Core.bundle.get("showmapgame.map.loading", "Generating world...")).pad(20f);
        loading.addCloseButton();
        boolean[] cancelled = {false};
        loading.hidden(() -> {
            if(!cancelled[0]){
                cancelled[0] = true;
                opening = false;
            }
        });
        loading.show();

        //Let the loading dialog render before the (synchronous) world generation starts.
        Core.app.post(() -> Core.app.post(() -> {
            if(cancelled[0]){
                opening = false;
                return;
            }
            cancelled[0] = true;
            loading.hide();
            opening = false;
            enter(sector);
        }));
    }

    public static void close(){
        if(!active || closing) return;
        closing = true;
        Core.app.post(SectorWorldPreview::exitPreview);
    }

    private static void enter(Sector sector){
        if(active) return;

        active = true;
        currentSector = sector;
        savedInfo = new SectorInfoSnapshot(sector.info);
        oldRendererMinZoom = renderer.minZoom;
        oldMinZoomInGame = renderer.minZoomInGame;
        oldMaxZoomInGame = renderer.maxZoomInGame;
        oldTargetScale = renderer.targetscale;
        oldCameraScale = renderer.camerascale;
        oldCameraWidth = camera.width;
        oldCameraHeight = camera.height;
        oldCameraPos.set(camera.position);
        oldPlanetVisible = ui.planet.visible;
        oldPlanetTouchable = ui.planet.touchable;
        oldHudTouchable = ui.hudGroup.touchable;

        try{
            logic.reset();

            ui.planet.visible = false;
            ui.planet.touchable = Touchable.disabled;
            ui.hudGroup.visible(() -> state.isGame() && !active);
            ui.hudGroup.visible = false;
            ui.hudGroup.touchable = Touchable.disabled;

            if(previewInput == null) previewInput = new PreviewInput();
            oldInput = control.input;
            if(oldInput != null) oldInput.remove();
            control.input = previewInput;

            WorldParams params = new WorldParams();
            params.saveInfo = false;
            world.loadSector(sector, params);

            //Undo any metadata side effects of world generation.
            savedInfo.restore(sector.info);

            Rules rules = state.rules;
            rules.waves = false;
            rules.waveTimer = false;
            rules.attackMode = false;
            rules.canGameOver = false;
            rules.pauseDisabled = true;
            rules.editor = false;
            rules.fog = false;
            rules.weather.clear();
            //Keep the preview out of campaign mode: prevents item unlocks and other campaign state changes.
            rules.sector = null;

            //Renderer clamps zoom to Scl.scl(minZoomInGame), which is derived from minZoom.
            //A tiny minZoom lets us define our own zoom-out limit that fits the whole sector.
            renderer.minZoom = 0.01f;

            state.set(State.paused);

            float scale = fitScale() * 0.92f;
            renderer.targetscale = scale;
            renderer.camerascale = scale;
            camera.position.set(world.unitWidth() / 2f, world.unitHeight() / 2f);
            camera.width = Core.graphics.getWidth() / scale;
            camera.height = Core.graphics.getHeight() / scale;
            camera.update();
            clampCamera();

            view = new PreviewView(sector);

            Dialog.DialogStyle style = new Dialog.DialogStyle();
            style.titleFont = Fonts.def;
            style.titleFontColor = Color.white;
            style.background = null;
            style.stageBackground = null;

            overlay = new Dialog("", style);
            overlay.setFillParent(true);
            overlay.setMovable(false);
            overlay.setResizable(false);
            overlay.cont.add(view).grow();
            overlay.show();

            Core.scene.setKeyboardFocus(view);
            Core.scene.setScrollFocus(view);
        }catch(Throwable e){
            Log.err("Show Map Game: failed to open world preview for " + sector, e);
            cleanup(true);
            ui.showErrorMessage(Core.bundle.get("showmapgame.map.error", "Failed to generate map preview."));
        }
    }

    private static void exitPreview(){
        if(!active) return;

        cleanup(true);
        closing = false;
        Core.settings.manualSave();
    }

    private static void cleanup(boolean resetWorld){
        try{
            if(overlay != null){
                Core.scene.setKeyboardFocus(null);
                Core.scene.setScrollFocus(null);
                overlay.remove();
            }
        }catch(Throwable e){
            Log.err("Show Map Game: failed to remove preview UI.", e);
        }
        overlay = null;
        view = null;

        if(resetWorld){
            try{
                logic.reset();
            }catch(Throwable e){
                Log.err("Show Map Game: failed to reset preview world.", e);
            }
        }

        if(currentSector != null && savedInfo != null){
            savedInfo.restore(currentSector.info);
        }

        renderer.minZoom = oldRendererMinZoom;
        renderer.minZoomInGame = oldMinZoomInGame;
        renderer.maxZoomInGame = oldMaxZoomInGame;
        renderer.targetscale = oldTargetScale;
        renderer.camerascale = oldCameraScale;
        camera.position.set(oldCameraPos);
        camera.width = oldCameraWidth;
        camera.height = oldCameraHeight;
        camera.update();

        try{
            if(oldInput != null && control.input == previewInput){
                control.input = oldInput;
                oldInput.add();
            }
        }catch(Throwable e){
            Log.err("Show Map Game: failed to restore input handler.", e);
        }

        ui.planet.visible = oldPlanetVisible;
        ui.planet.touchable = oldPlanetTouchable;
        ui.hudGroup.touchable = oldHudTouchable;
        ui.hudGroup.visible = state.isGame();

        active = false;
        closing = false;
        opening = false;
        currentSector = null;
        savedInfo = null;
    }

    private static float fitScale(){
        return Math.min(
            Core.graphics.getWidth() / (float)Math.max(1, world.unitWidth()),
            Core.graphics.getHeight() / (float)Math.max(1, world.unitHeight())
        );
    }

    private static float minPreviewScale(){
        return fitScale() * 0.78f;
    }

    private static void clampCamera(){
        if(world == null) return;

        float scale = Math.max(renderer.camerascale, 0.0001f);
        float halfW = Core.graphics.getWidth() / (2f * scale);
        float halfH = Core.graphics.getHeight() / (2f * scale);
        float w = world.unitWidth();
        float h = world.unitHeight();

        if(w <= halfW * 2f){
            camera.position.x = w / 2f;
        }else{
            camera.position.x = Mathf.clamp(camera.position.x, halfW, w - halfW);
        }

        if(h <= halfH * 2f){
            camera.position.y = h / 2f;
        }else{
            camera.position.y = Mathf.clamp(camera.position.y, halfH, h - halfH);
        }
    }

    private static void zoomAt(float screenX, float screenY, float factor){
        if(!active) return;

        float oldScale = renderer.camerascale;
        float maxScale = Math.max(renderer.maxScale(), minPreviewScale());
        float newScale = Mathf.clamp(oldScale * factor, minPreviewScale(), maxScale);
        if(Mathf.equal(oldScale, newScale, 0.0001f)) return;

        float w = Core.graphics.getWidth();
        float h = Core.graphics.getHeight();
        float worldX = camera.position.x + (screenX - w / 2f) / oldScale;
        float worldY = camera.position.y + (screenY - h / 2f) / oldScale;

        renderer.targetscale = newScale;
        renderer.camerascale = newScale;
        camera.position.x = worldX - (screenX - w / 2f) / newScale;
        camera.position.y = worldY - (screenY - h / 2f) / newScale;
        clampCamera();
    }

    private static void zoomCenter(float factor){
        zoomAt(Core.graphics.getWidth() / 2f, Core.graphics.getHeight() / 2f, factor);
    }

    private static class PreviewInput extends InputHandler{
        @Override
        public void useSchematic(Schematic schem, boolean checkHidden){
        }

        @Override
        public void update(){
        }

        @Override
        public void updateSelectQuadtree(){
        }

        @Override
        public void updateState(){
        }

        @Override
        public void reset(){
        }

        @Override
        public void drawCommanded(){
        }

        @Override
        public void drawBottom(){
        }

        @Override
        public void drawTop(){
        }
    }

    private static class PreviewView extends Table{
        private final Sector sector;
        private boolean dragging;
        private float lastMouseX, lastMouseY;

        PreviewView(Sector sector){
            this.sector = sector;
            touchable = Touchable.enabled;
            top();

            Table header = new Table(Styles.black6);
            header.add(Core.bundle.format("showmapgame.map.title", sector.name()))
                .style(Styles.outlineLabel).pad(6f, 14f, 6f, 14f);
            add(header).left().pad(8f).row();

            add().grow().row();

            Table footer = new Table();
            footer.button("@back", Icon.left, SectorWorldPreview::close).size(200f, 54f).pad(2f);
            footer.add(Core.bundle.get("showmapgame.map.hint", "Drag to pan, scroll to zoom, WASD to move"))
                .style(Styles.outlineLabel).color(Color.lightGray).expandX().center().pad(2f);
            footer.table(t -> {
                t.button("-", () -> zoomCenter(1f / 1.25f)).size(54f, 54f).pad(2f);
                t.button("+", () -> zoomCenter(1.25f)).size(54f, 54f).pad(2f);
            }).right().pad(2f);
            add(footer).growX().pad(8f);

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft || button == KeyCode.mouseMiddle || button == KeyCode.mouseRight){
                        dragging = true;
                        lastMouseX = Core.input.mouseX();
                        lastMouseY = Core.input.mouseY();
                        return true;
                    }
                    return false;
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(!dragging) return;

                    float mx = Core.input.mouseX();
                    float my = Core.input.mouseY();
                    float dx = mx - lastMouseX;
                    float dy = my - lastMouseY;
                    lastMouseX = mx;
                    lastMouseY = my;

                    float scale = Math.max(renderer.camerascale, 0.0001f);
                    camera.position.x -= dx / scale;
                    camera.position.y -= dy / scale;
                    clampCamera();
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    dragging = false;
                }

                @Override
                public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                    zoomAt(Core.input.mouseX(), Core.input.mouseY(), amountY > 0f ? 1.15f : 1f / 1.15f);
                    return true;
                }

                @Override
                public boolean keyDown(InputEvent event, KeyCode key){
                    if(key == KeyCode.escape || key == KeyCode.back){
                        SectorWorldPreview.close();
                        return true;
                    }
                    return false;
                }
            });
        }

        @Override
        public void act(float delta){
            super.act(delta);

            if(!active || view != this || getScene() == null) return;

            //Keep world animations (water, conveyor surfaces, etc.) running while logic is paused.
            Time.update();

            Element hover = Core.scene.getHoverElement();
            if(hover != null && hover.isDescendantOf(this)){
                requestScroll();
            }

            float dx = 0f, dy = 0f;
            if(Core.input.keyDown(KeyCode.w) || Core.input.keyDown(KeyCode.up)) dy += 1f;
            if(Core.input.keyDown(KeyCode.s) || Core.input.keyDown(KeyCode.down)) dy -= 1f;
            if(Core.input.keyDown(KeyCode.a) || Core.input.keyDown(KeyCode.left)) dx -= 1f;
            if(Core.input.keyDown(KeyCode.d) || Core.input.keyDown(KeyCode.right)) dx += 1f;

            if(dx != 0f || dy != 0f){
                float len = (float)Math.sqrt(dx * dx + dy * dy);
                float speed = 650f / Math.max(renderer.camerascale, 0.0001f);
                camera.position.x += dx / len * speed * delta;
                camera.position.y += dy / len * speed * delta;
                clampCamera();
            }
        }
    }

    private static class SectorInfoSnapshot{
        final boolean hasCore, waves, attack, hasSpawns, wasCaptured, shown;
        final int storageCapacity, lastWidth, lastHeight, attempts, wave, winWave, spawnPosition, waveVersion;
        final float waveSpacing, minutesCaptured, lightCoverage;
        final String lastPresetName, name, icon;
        final Sector origin, destination;
        final UnlockableContent contentIcon;
        final Seq<UnlockableContent> resources;
        final Block bestCoreType;
        final ItemSeq items;

        SectorInfoSnapshot(SectorInfo info){
            hasCore = info.hasCore;
            waves = info.waves;
            attack = info.attack;
            hasSpawns = info.hasSpawns;
            wasCaptured = info.wasCaptured;
            shown = info.shown;
            storageCapacity = info.storageCapacity;
            lastWidth = info.lastWidth;
            lastHeight = info.lastHeight;
            attempts = info.attempts;
            wave = info.wave;
            winWave = info.winWave;
            spawnPosition = info.spawnPosition;
            waveVersion = info.waveVersion;
            waveSpacing = info.waveSpacing;
            minutesCaptured = info.minutesCaptured;
            lightCoverage = info.lightCoverage;
            lastPresetName = info.lastPresetName;
            name = info.name;
            icon = info.icon;
            origin = info.origin;
            destination = info.destination;
            contentIcon = info.contentIcon;
            resources = info.resources;
            bestCoreType = info.bestCoreType;
            items = info.items;
        }

        void restore(SectorInfo info){
            info.hasCore = hasCore;
            info.waves = waves;
            info.attack = attack;
            info.hasSpawns = hasSpawns;
            info.wasCaptured = wasCaptured;
            info.shown = shown;
            info.storageCapacity = storageCapacity;
            info.lastWidth = lastWidth;
            info.lastHeight = lastHeight;
            info.attempts = attempts;
            info.wave = wave;
            info.winWave = winWave;
            info.spawnPosition = spawnPosition;
            info.waveVersion = waveVersion;
            info.waveSpacing = waveSpacing;
            info.minutesCaptured = minutesCaptured;
            info.lightCoverage = lightCoverage;
            info.lastPresetName = lastPresetName;
            info.name = name;
            info.icon = icon;
            info.origin = origin;
            info.destination = destination;
            info.contentIcon = contentIcon;
            info.resources = resources;
            info.bestCoreType = bestCoreType;
            info.items = items;
        }
    }
}
