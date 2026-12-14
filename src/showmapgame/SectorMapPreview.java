package showmapgame;

import arc.Core;
import arc.graphics.Color;
import arc.graphics.Pixmap;
import arc.graphics.Texture;
import arc.graphics.Texture.TextureFilter;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.TextureRegion;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.struct.ObjectMap;
import arc.util.Log;
import mindustry.Vars;
import mindustry.core.World;
import mindustry.game.Rules;
import mindustry.game.Teams;
import mindustry.io.MapIO;
import mindustry.maps.generators.FileMapGenerator;
import mindustry.type.Sector;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.world.Tiles;
import mindustry.world.WorldParams;

import static mindustry.Vars.*;

/** Generates and shows a read-only preview of a sector's full map. */
public class SectorMapPreview{
    private static final ObjectMap<Sector, Texture> cache = new ObjectMap<>();
    private static World previewWorld;

    public static void show(Sector sector){
        if(sector == null) return;

        Texture cached = cache.get(sector);
        if(cached != null){
            showDialog(sector, cached);
            return;
        }

        BaseDialog loading = new BaseDialog(Core.bundle.format("showmapgame.map.title", sector.name()));
        loading.cont.add(Core.bundle.get("showmapgame.map.loading", "Generating map...")).pad(20f);
        loading.addCloseButton();
        boolean[] cancelled = {false};
        loading.hidden(() -> cancelled[0] = true);
        loading.show();

        // Let the loading dialog render at least once before the main thread generates the map.
        Core.app.post(() -> Core.app.post(() -> {
            if(cancelled[0] || !loading.isShown()) return;
            loading.hide();

            Texture texture = null;
            try{
                texture = generateTexture(sector);
            }catch(Throwable e){
                Log.err("Show Map Game: failed to generate preview for " + sector, e);
            }

            if(texture == null){
                ui.showErrorMessage(Core.bundle.get("showmapgame.map.error", "Failed to generate map preview."));
                return;
            }

            cache.put(sector, texture);
            showDialog(sector, texture);
        }));
    }

    private static void showDialog(Sector sector, Texture texture){
        BaseDialog dialog = new BaseDialog(Core.bundle.format("showmapgame.map.title", sector.name()));
        MapView view = new MapView(texture);

        dialog.cont.add(view).grow().pad(8f).row();
        dialog.cont.add(Core.bundle.get("showmapgame.map.hint", "Scroll to zoom, drag to pan"))
            .color(Color.lightGray).pad(4f);
        dialog.addCloseButton();
        dialog.hidden(view::deactivate);
        dialog.show();
    }

    private static Texture generateTexture(Sector sector) throws Exception{
        Pixmap pixmap = generatePixmap(sector);
        if(pixmap == null) return null;

        Texture texture = new Texture(pixmap);
        texture.setFilter(TextureFilter.linear);
        pixmap.dispose();
        return texture;
    }

    private static Pixmap generatePixmap(Sector sector) throws Exception{
        //Preset sectors are backed by a real map file; use its preview generator directly.
        if(sector.preset != null && sector.preset.generator != null && sector.preset.generator.map != null){
            FileMapGenerator fmg = sector.preset.generator;
            return MapIO.generatePreview(fmg.map);
        }

        if(sector.planet == null || sector.planet.generator == null || Vars.state == null) return null;

        int size = sector.getSize();
        if(size <= 0) return null;

        Tiles tiles = new Tiles(size, size);
        World oldWorld = Vars.world;
        Rules oldRules = Vars.state.rules;
        Teams oldTeams = Vars.state.teams;
        boolean oldAttack = sector.info.attack;
        int oldWinWave = sector.info.winWave;

        Rules previewRules = oldRules.copy();
        sector.planet.applyRules(previewRules, false);
        previewRules.sector = sector;
        //Prevents generated buildings from being registered in Groups.build.
        previewRules.editor = true;

        World tempWorld = getPreviewWorld();
        tempWorld.tiles = tiles;
        tempWorld.setGenerating(true);

        try{
            Vars.world = tempWorld;
            Vars.state.rules = previewRules;
            Vars.state.teams = new Teams();

            WorldParams params = new WorldParams();
            params.saveInfo = false;
            sector.planet.generator.generate(tiles, sector, params);
            sector.planet.generator.postGenerate(tiles);
        }finally{
            Vars.world = oldWorld;
            Vars.state.rules = oldRules;
            Vars.state.teams = oldTeams;
            sector.info.attack = oldAttack;
            sector.info.winWave = oldWinWave;
            tempWorld.setGenerating(false);
            tempWorld.tiles = new Tiles(0, 0);
        }

        return MapIO.generatePreview(tiles);
    }

    private static World getPreviewWorld(){
        if(previewWorld == null){
            previewWorld = new World();
        }
        return previewWorld;
    }

    private static class MapView extends Element{
        private final TextureRegion region;
        private float zoom = 1f;
        private float panX, panY;
        private float lastX, lastY;
        private boolean dragging;
        private boolean active = true;

        MapView(Texture texture){
            region = new TextureRegion(texture);
            touchable = Touchable.enabled;

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft || button == KeyCode.mouseMiddle || button == KeyCode.mouseRight){
                        dragging = true;
                        lastX = x;
                        lastY = y;
                        return true;
                    }
                    return false;
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(!dragging) return;
                    panX += x - lastX;
                    panY += y - lastY;
                    lastX = x;
                    lastY = y;
                    clampPan();
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    dragging = false;
                }

                @Override
                public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                    zoom = Mathf.clamp(zoom * (amountY > 0f ? 1.15f : 1f / 1.15f), 1f, 8f);
                    clampPan();
                    return true;
                }
            });
        }

        void deactivate(){
            active = false;
        }

        private float fitScale(){
            if(width <= 0f || height <= 0f) return 1f;
            return Math.min(width / (float)region.width, height / (float)region.height);
        }

        private void clampPan(){
            if(width <= 0f || height <= 0f) return;

            float scale = fitScale() * zoom;
            float mapW = region.width * scale;
            float mapH = region.height * scale;
            float maxX = Math.max(0f, (mapW - width) / 2f);
            float maxY = Math.max(0f, (mapH - height) / 2f);

            panX = Mathf.clamp(panX, -maxX, maxX);
            panY = Mathf.clamp(panY, -maxY, maxY);
        }

        @Override
        public void act(float delta){
            super.act(delta);

            if(active && getScene() != null){
                Element hover = Core.scene.getHoverElement();
                if(hover != null && hover.isDescendantOf(this)){
                    requestScroll();
                }
            }

            if(zoom <= 1.0001f){
                panX = panY = 0f;
            }else{
                clampPan();
            }
        }

        @Override
        public void draw(){
            if(!clipBegin()) return;

            Draw.color(Color.black, 0.9f);
            Fill.rect(x, y, width, height);

            float scale = fitScale() * zoom;
            Draw.color(Color.white);
            Draw.rect(
                region,
                x + width / 2f + panX,
                y + height / 2f + panY,
                region.width * scale,
                region.height * scale
            );
            Draw.reset();

            clipEnd();
        }
    }
}
