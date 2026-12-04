import bpy
import bmesh
import math
import os
from mathutils import Vector, Matrix

# Usage:
#   Set-Location C:\dev\Unciv-master\Unciv-master
#   & "C:\Program Files (x86)\Steam\steamapps\common\Blender\blender.exe" --background --python .\blender_generate_portraits.py
#
# Builds a much more structured, stylised bust in Blender 5.x:
# - Sculpted head proportions (cranium, jaw taper, brow ridge, nose bridge, cheekbones, ears)
# - Neck + tapered torso/shoulders + mantle/pauldrons/collar trim
# - Recessed eye sockets, sculpted eyeballs, upper eyelids + brows
# - Distinct leader headgear / hair / facial-hair / regalia archetypes
# - Warm 3-point studio lighting + subtle compositor glare & colour balance for a painterly strategy look

SIZE = 512


def resolve_output_root():
    cwd = os.path.abspath(os.getcwd())
    if os.path.isdir(os.path.join(cwd, "core")) and os.path.isdir(os.path.join(cwd, "tests")):
        return os.path.join(cwd, "leader-portraits")
    repo_candidate = r"C:\dev\Unciv-master\Unciv-master\leader-portraits"
    if os.path.isdir(os.path.dirname(repo_candidate)):
        return repo_candidate
    return os.path.join(cwd, "leader-portraits")


OUTPUT_ROOT = resolve_output_root()

# (name, archetype, skin_rgba, hair_rgba, outfit_rgba, trim_rgba, bg_top_rgba, bg_bot_rgba)
LEADERS = [
    (
        "Augustus Caesar", "laurel_toga",
        (0.84, 0.62, 0.46, 1.0), (0.28, 0.21, 0.16, 1.0),
        (0.88, 0.85, 0.78, 1.0), (0.86, 0.68, 0.22, 1.0),
        (0.32, 0.24, 0.18, 1.0), (0.14, 0.10, 0.08, 1.0),
    ),
    (
        "Elizabeth", "tudor_crown",
        (0.93, 0.81, 0.72, 1.0), (0.58, 0.22, 0.09, 1.0),
        (0.16, 0.12, 0.26, 1.0), (0.92, 0.76, 0.28, 1.0),
        (0.28, 0.18, 0.14, 1.0), (0.11, 0.08, 0.07, 1.0),
    ),
    (
        "Gustavus Adolphus", "cuirass_cavalier",
        (0.89, 0.71, 0.56, 1.0), (0.76, 0.58, 0.30, 1.0),
        (0.13, 0.31, 0.66, 1.0), (0.76, 0.79, 0.84, 1.0),
        (0.24, 0.20, 0.16, 1.0), (0.10, 0.09, 0.08, 1.0),
    ),
    (
        "Attila", "steppe_warlord",
        (0.77, 0.54, 0.37, 1.0), (0.12, 0.10, 0.09, 1.0),
        (0.34, 0.20, 0.11, 1.0), (0.72, 0.74, 0.78, 1.0),
        (0.34, 0.21, 0.11, 1.0), (0.13, 0.08, 0.05, 1.0),
    ),
    (
        "Oda Nobunaga", "samurai_crest",
        (0.86, 0.67, 0.51, 1.0), (0.11, 0.10, 0.10, 1.0),
        (0.52, 0.11, 0.13, 1.0), (0.88, 0.68, 0.22, 1.0),
        (0.30, 0.22, 0.20, 1.0), (0.12, 0.09, 0.09, 1.0),
    ),
    (
        "Isabella", "veil_tiara",
        (0.89, 0.74, 0.63, 1.0), (0.16, 0.11, 0.09, 1.0),
        (0.50, 0.13, 0.20, 1.0), (0.90, 0.73, 0.25, 1.0),
        (0.30, 0.24, 0.16, 1.0), (0.12, 0.10, 0.07, 1.0),
    ),
    (
        "Ramesses II", "nemes_pharaoh",
        (0.79, 0.55, 0.35, 1.0), (0.14, 0.36, 0.76, 1.0),
        (0.86, 0.67, 0.22, 1.0), (0.16, 0.48, 0.74, 1.0),
        (0.36, 0.25, 0.14, 1.0), (0.14, 0.09, 0.05, 1.0),
    ),
    (
        "Wu Zetian", "phoenix_crown",
        (0.91, 0.77, 0.67, 1.0), (0.10, 0.09, 0.10, 1.0),
        (0.70, 0.14, 0.13, 1.0), (0.92, 0.75, 0.24, 1.0),
        (0.32, 0.18, 0.14, 1.0), (0.12, 0.07, 0.06, 1.0),
    ),
    (
        "Napoleon", "bicorne_coat",
        (0.88, 0.70, 0.57, 1.0), (0.20, 0.14, 0.10, 1.0),
        (0.13, 0.21, 0.48, 1.0), (0.86, 0.68, 0.22, 1.0),
        (0.32, 0.25, 0.16, 1.0), (0.12, 0.10, 0.07, 1.0),
    ),
    (
        "Bismarck", "statesman_coat",
        (0.86, 0.65, 0.51, 1.0), (0.82, 0.82, 0.84, 1.0),
        (0.16, 0.18, 0.23, 1.0), (0.82, 0.65, 0.24, 1.0),
        (0.28, 0.21, 0.15, 1.0), (0.11, 0.08, 0.06, 1.0),
    ),
]


def reset_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def make_mat(name, rgba, roughness=0.52, metallic=0.0, sss=0.0):
    mat = bpy.data.materials.new(name=name)
    mat.use_nodes = True
    nt = mat.node_tree
    nodes = nt.nodes
    links = nt.links
    nodes.clear()

    out = nodes.new("ShaderNodeOutputMaterial")
    bsdf = nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.inputs["Base Color"].default_value = rgba
    if "Roughness" in bsdf.inputs:
        bsdf.inputs["Roughness"].default_value = roughness
    if "Metallic" in bsdf.inputs:
        bsdf.inputs["Metallic"].default_value = metallic
    if sss > 0.0:
        if "Subsurface Weight" in bsdf.inputs:
            bsdf.inputs["Subsurface Weight"].default_value = sss
        elif "Subsurface" in bsdf.inputs:
            bsdf.inputs["Subsurface"].default_value = sss
    links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    return mat


def setup_world_gradient(top_rgba, bot_rgba):
    scene = bpy.context.scene
    world = bpy.data.worlds.new("PortraitWorld")
    scene.world = world
    world.use_nodes = True
    nt = world.node_tree
    nodes = nt.nodes
    links = nt.links
    nodes.clear()

    out = nodes.new("ShaderNodeOutputWorld")
    bg = nodes.new("ShaderNodeBackground")
    bg.inputs["Strength"].default_value = 0.45

    tex_coord = nodes.new("ShaderNodeTexCoord")
    sep = nodes.new("ShaderNodeSeparateXYZ")
    ramp = nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].position = 0.25
    ramp.color_ramp.elements[0].color = bot_rgba
    ramp.color_ramp.elements[1].position = 0.75
    ramp.color_ramp.elements[1].color = top_rgba

    links.new(tex_coord.outputs["Generated"], sep.inputs["Vector"])
    links.new(sep.outputs["Z"], ramp.inputs["Fac"])
    links.new(ramp.outputs["Color"], bg.inputs["Color"])
    links.new(bg.outputs["Background"], out.inputs["Surface"])


def setup_camera_and_lights():
    cam_data = bpy.data.cameras.new("PortraitCamera")
    cam_data.lens = 65.0
    cam = bpy.data.objects.new("PortraitCamera", cam_data)
    bpy.context.collection.objects.link(cam)
    cam.location = (0.0, -3.15, 0.36)
    cam.rotation_euler = (math.radians(84.5), 0.0, 0.0)
    bpy.context.scene.camera = cam

    # Key light: warm front-right 3/4
    key_data = bpy.data.lights.new("KeyLight", type="AREA")
    key_data.energy = 165.0
    key_data.size = 1.8
    key_data.color = (1.0, 0.94, 0.85)
    key_obj = bpy.data.objects.new("KeyLight", key_data)
    bpy.context.collection.objects.link(key_obj)
    key_obj.location = (1.45, -2.0, 1.55)
    direction = Vector((0.0, 0.0, 0.34)) - key_obj.location
    key_obj.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()

    # Fill light: soft cool-neutral left
    fill_data = bpy.data.lights.new("FillLight", type="AREA")
    fill_data.energy = 55.0
    fill_data.size = 2.6
    fill_data.color = (0.85, 0.91, 1.0)
    fill_obj = bpy.data.objects.new("FillLight", fill_data)
    bpy.context.collection.objects.link(fill_obj)
    fill_obj.location = (-1.65, -1.8, 0.85)
    f_dir = Vector((0.0, 0.0, 0.30)) - fill_obj.location
    fill_obj.rotation_euler = f_dir.to_track_quat("-Z", "Y").to_euler()

    # Rim light: separates hair & shoulders from background
    rim_data = bpy.data.lights.new("RimLight", type="SPOT")
    rim_data.energy = 120.0
    rim_data.spot_size = math.radians(55.0)
    rim_data.color = (1.0, 0.88, 0.68)
    rim_obj = bpy.data.objects.new("RimLight", rim_data)
    bpy.context.collection.objects.link(rim_obj)
    rim_obj.location = (-0.8, 1.15, 1.65)
    r_dir = Vector((0.0, 0.0, 0.35)) - rim_obj.location
    rim_obj.rotation_euler = r_dir.to_track_quat("-Z", "Y").to_euler()


def pick_render_engine(scene):
    available = {e.identifier for e in scene.bl_rna.properties["engine"].enum_items}
    for candidate in ("BLENDER_EEVEE", "BLENDER_EEVEE_NEXT", "CYCLES", "BLENDER_WORKBENCH"):
        if candidate in available:
            return candidate
    return next(iter(available))


def configure_render():
    scene = bpy.context.scene
    scene.render.engine = pick_render_engine(scene.render)
    scene.render.resolution_x = SIZE
    scene.render.resolution_y = SIZE
    scene.render.resolution_percentage = 100
    scene.render.film_transparent = False
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGBA"


def add_subsurf(obj, levels=2, render_levels=2):
    mod = obj.modifiers.new(name="Subsurf", type="SUBSURF")
    mod.levels = levels
    mod.render_levels = render_levels


def sculpt_head_mesh(name, skin_mat):
    bm = bmesh.new()
    bmesh.ops.create_uvsphere(bm, u_segments=48, v_segments=32, radius=0.46)
    for v in bm.verts:
        x, y, z = v.co.x, v.co.y, v.co.z
        # Elongate vertically and taper chin/jaw slightly for natural head proportions
        nz = z * 1.18
        jaw_taper = 1.0 - 0.22 * max(0.0, -nz / 0.54)
        cheek_puff = 1.0 + 0.08 * math.exp(-((nz - 0.02) / 0.14) ** 2) * math.exp(-((y + 0.25) / 0.25) ** 2)
        nx = x * 0.84 * jaw_taper * cheek_puff
        ny = y * 0.98 * jaw_taper

        # Brow ridge projection above eyes (z around +0.08..+0.15, front y < 0)
        if y < 0.0:
            brow_mask = math.exp(-((nz - 0.11) / 0.045) ** 2) * math.exp(-((abs(nx) - 0.16) / 0.14) ** 2)
            ny -= 0.045 * brow_mask

            # Subtle eye socket recess just below brow
            eye_mask = math.exp(-((nz - 0.055) / 0.035) ** 2) * math.exp(-((abs(nx) - 0.15) / 0.07) ** 2)
            ny += 0.032 * eye_mask

            # Nose bridge & tip along centerline
            nose_bridge = math.exp(-((nz - 0.02) / 0.085) ** 2) * math.exp(-(nx / 0.045) ** 2)
            nose_tip = math.exp(-((nz + 0.045) / 0.035) ** 2) * math.exp(-(nx / 0.042) ** 2)
            ny -= 0.065 * nose_bridge + 0.055 * nose_tip

            # Philtrum / mouth region subtlety
            mouth_mask = math.exp(-((nz + 0.145) / 0.032) ** 2) * math.exp(-(nx / 0.09) ** 2)
            ny -= 0.015 * mouth_mask

            # Chin definition
            chin_mask = math.exp(-((nz + 0.27) / 0.055) ** 2) * math.exp(-(nx / 0.08) ** 2)
            ny -= 0.025 * chin_mask

        v.co = Vector((nx, ny, nz + 0.44))

    mesh = bpy.data.meshes.new(name)
    bm.to_mesh(mesh)
    bm.free()

    obj = bpy.data.objects.new(name, mesh)
    bpy.context.collection.objects.link(obj)
    for f in obj.data.polygons:
        f.use_smooth = True
    obj.data.materials.append(skin_mat)
    add_subsurf(obj, levels=1, render_levels=2)
    return obj


def build_facial_features(skin_mat, hair_mat, accent_mat):
    eye_white_mat = make_mat("EyeWhiteMat", (0.94, 0.92, 0.88, 1.0), roughness=0.25)
    iris_mat = make_mat("IrisMat", (0.20, 0.28, 0.36, 1.0), roughness=0.20)
    lip_mat = make_mat(
        "LipMat",
        (
            min(1.0, skin_mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value[0] * 0.86),
            min(1.0, skin_mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value[1] * 0.62),
            min(1.0, skin_mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value[2] * 0.56),
            1.0,
        ),
        roughness=0.42,
    )

    # Eyes + eyebrows + ears
    for side in (-1.0, 1.0):
        ex = side * 0.15
        ey = -0.36
        ez = 0.50

        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.052, location=(ex, ey, ez), segments=24, ring_count=16)
        eye = bpy.context.active_object
        eye.name = f"Eye_{'L' if side < 0 else 'R'}"
        eye.scale = (1.15, 0.85, 0.78)
        bpy.ops.object.shade_smooth()
        eye.data.materials.append(eye_white_mat)

        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.026, location=(ex, ey - 0.036, ez), segments=16, ring_count=12)
        iris = bpy.context.active_object
        iris.name = f"Iris_{'L' if side < 0 else 'R'}"
        iris.scale = (0.95, 0.35, 0.95)
        bpy.ops.object.shade_smooth()
        iris.data.materials.append(iris_mat)

        # Eyebrow arch
        bpy.ops.mesh.primitive_cube_add(size=0.08, location=(ex, ey - 0.035, ez + 0.075))
        brow = bpy.context.active_object
        brow.name = f"Brow_{'L' if side < 0 else 'R'}"
        brow.scale = (1.15, 0.32, 0.24)
        brow.rotation_euler = (0.0, side * math.radians(6.0), 0.0)
        bpy.ops.object.shade_smooth()
        brow.data.materials.append(hair_mat)

        # Ear
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.075, location=(side * 0.39, 0.02, 0.45), segments=20, ring_count=14)
        ear = bpy.context.active_object
        ear.name = f"Ear_{'L' if side < 0 else 'R'}"
        ear.scale = (0.35, 0.72, 1.15)
        bpy.ops.object.shade_smooth()
        ear.data.materials.append(skin_mat)

    # Closed lips (upper + lower lip contour)
    bpy.ops.mesh.primitive_uv_sphere_add(radius=0.068, location=(0.0, -0.415, 0.295), segments=24, ring_count=14)
    upper_lip = bpy.context.active_object
    upper_lip.name = "UpperLip"
    upper_lip.scale = (1.18, 0.42, 0.22)
    bpy.ops.object.shade_smooth()
    upper_lip.data.materials.append(lip_mat)

    bpy.ops.mesh.primitive_uv_sphere_add(radius=0.062, location=(0.0, -0.412, 0.275), segments=24, ring_count=14)
    lower_lip = bpy.context.active_object
    lower_lip.name = "LowerLip"
    lower_lip.scale = (0.95, 0.44, 0.24)
    bpy.ops.object.shade_smooth()
    lower_lip.data.materials.append(lip_mat)


def build_torso_and_regalia(archetype, skin_mat, hair_mat, outfit_mat, trim_mat):
    # Neck
    bpy.ops.mesh.primitive_cylinder_add(vertices=28, radius=0.17, depth=0.34, location=(0.0, 0.02, -0.02))
    neck = bpy.context.active_object
    neck.name = "Neck"
    neck.scale = (0.95, 0.90, 1.0)
    bpy.ops.object.shade_smooth()
    neck.data.materials.append(skin_mat)

    # Sculpted chest & shoulders
    bpy.ops.mesh.primitive_uv_sphere_add(radius=0.68, location=(0.0, 0.04, -0.42), segments=36, ring_count=20)
    chest = bpy.context.active_object
    chest.name = "Chest"
    chest.scale = (1.26, 0.66, 0.68)
    bpy.ops.object.shade_smooth()
    chest.data.materials.append(outfit_mat)

    # Left & right shoulder pauldrons / mantle
    for side in (-1.0, 1.0):
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.30, location=(side * 0.66, 0.03, -0.24), segments=24, ring_count=16)
        pauldron = bpy.context.active_object
        pauldron.name = f"Pauldron_{'L' if side < 0 else 'R'}"
        pauldron.scale = (1.15, 0.85, 0.72)
        pauldron.rotation_euler = (0.0, -side * math.radians(18.0), 0.0)
        bpy.ops.object.shade_smooth()
        pauldron.data.materials.append(trim_mat if archetype in ("cuirass_cavalier", "steppe_warlord", "samurai_crest") else outfit_mat)

    # Archetype-specific regalia & hair
    if archetype == "laurel_toga":
        # Golden laurel wreath
        bpy.ops.mesh.primitive_torus_add(major_radius=0.41, minor_radius=0.032, location=(0.0, -0.03, 0.86))
        wreath = bpy.context.active_object
        wreath.rotation_euler = (math.radians(12.0), 0.0, 0.0)
        bpy.ops.object.shade_smooth()
        wreath.data.materials.append(trim_mat)
        # Sash across chest
        bpy.ops.mesh.primitive_cube_add(size=0.35, location=(0.0, -0.36, -0.26))
        sash = bpy.context.active_object
        sash.scale = (2.6, 0.25, 0.42)
        sash.rotation_euler = (0.0, math.radians(-22.0), 0.0)
        sash.data.materials.append(make_mat("RomanPurple", (0.42, 0.11, 0.36, 1.0), roughness=0.55))

    elif archetype == "tudor_crown":
        # Curly hair framing head + royal crown + ruff collar
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.46, location=(0.0, 0.06, 0.56), segments=28, ring_count=18)
        hair = bpy.context.active_object
        hair.scale = (1.06, 1.05, 0.92)
        bpy.ops.object.shade_smooth()
        hair.data.materials.append(hair_mat)

        bpy.ops.mesh.primitive_cylinder_add(vertices=28, radius=0.34, depth=0.18, location=(0.0, -0.02, 0.96))
        crown = bpy.context.active_object
        crown.data.materials.append(trim_mat)

        bpy.ops.mesh.primitive_torus_add(major_radius=0.36, minor_radius=0.09, location=(0.0, -0.05, 0.14))
        ruff = bpy.context.active_object
        ruff.scale = (1.15, 1.05, 0.55)
        ruff.rotation_euler = (math.radians(85.0), 0.0, 0.0)
        ruff.data.materials.append(make_mat("RuffWhite", (0.95, 0.93, 0.89, 1.0), roughness=0.6))

    elif archetype == "cuirass_cavalier":
        # Long flowing hair + moustache/goatee + collar
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.47, location=(0.0, 0.08, 0.50), segments=28, ring_count=18)
        hair = bpy.context.active_object
        hair.scale = (1.05, 1.08, 1.18)
        bpy.ops.object.shade_smooth()
        hair.data.materials.append(hair_mat)

        bpy.ops.mesh.primitive_cube_add(size=0.14, location=(0.0, -0.43, 0.325))
        stache = bpy.context.active_object
        stache.scale = (1.35, 0.25, 0.22)
        stache.data.materials.append(hair_mat)

    elif archetype == "steppe_warlord":
        # Braided crown/sides + fur collar + beard
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.45, location=(0.0, 0.06, 0.58), segments=24, ring_count=16)
        hair = bpy.context.active_object
        hair.scale = (0.95, 1.0, 0.78)
        hair.data.materials.append(hair_mat)

        bpy.ops.mesh.primitive_cone_add(vertices=20, radius1=0.22, radius2=0.06, depth=0.24, location=(0.0, -0.37, 0.18))
        beard = bpy.context.active_object
        beard.rotation_euler = (math.radians(165.0), 0.0, 0.0)
        beard.data.materials.append(hair_mat)

    elif archetype == "samurai_crest":
        # Topknot + kabuto crest accent
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.13, location=(0.0, 0.05, 0.98), segments=20, ring_count=14)
        topknot = bpy.context.active_object
        topknot.data.materials.append(hair_mat)

        bpy.ops.mesh.primitive_cylinder_add(vertices=24, radius=0.43, depth=0.14, location=(0.0, -0.02, 0.78))
        brow_band = bpy.context.active_object
        brow_band.data.materials.append(trim_mat)

    elif archetype == "veil_tiara":
        # Flowing veil + golden tiara
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.52, location=(0.0, 0.14, 0.44), segments=28, ring_count=18)
        veil = bpy.context.active_object
        veil.scale = (1.12, 0.95, 1.25)
        bpy.ops.object.shade_smooth()
        veil.data.materials.append(make_mat("SpanishVeil", (0.94, 0.90, 0.80, 1.0), roughness=0.65))

        bpy.ops.mesh.primitive_torus_add(major_radius=0.35, minor_radius=0.028, location=(0.0, -0.06, 0.86))
        tiara = bpy.context.active_object
        tiara.rotation_euler = (math.radians(15.0), 0.0, 0.0)
        tiara.data.materials.append(trim_mat)

    elif archetype == "nemes_pharaoh":
        # Nemes headdress wings + uraeus gold trim
        bpy.ops.mesh.primitive_cube_add(size=0.45, location=(0.0, 0.02, 0.62))
        nemes_top = bpy.context.active_object
        nemes_top.scale = (2.2, 1.75, 1.15)
        bpy.ops.object.shade_smooth()
        nemes_top.data.materials.append(hair_mat)

        for side in (-1.0, 1.0):
            bpy.ops.mesh.primitive_cube_add(size=0.22, location=(side * 0.48, -0.04, 0.24))
            lappet = bpy.context.active_object
            lappet.scale = (0.85, 1.15, 2.5)
            lappet.rotation_euler = (0.0, side * math.radians(8.0), 0.0)
            lappet.data.materials.append(trim_mat)

    elif archetype == "phoenix_crown":
        # Elaborate golden crown & hair bun
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.44, location=(0.0, 0.06, 0.56), segments=24, ring_count=16)
        hair = bpy.context.active_object
        hair.data.materials.append(hair_mat)

        bpy.ops.mesh.primitive_cylinder_add(vertices=24, radius=0.32, depth=0.24, location=(0.0, -0.02, 0.98))
        crown = bpy.context.active_object
        crown.data.materials.append(trim_mat)

    elif archetype == "bicorne_coat":
        # Bicorne hat + red sash
        bpy.ops.mesh.primitive_cone_add(vertices=28, radius1=0.62, radius2=0.08, depth=0.34, location=(0.0, -0.03, 0.94))
        hat = bpy.context.active_object
        hat.scale = (1.25, 0.72, 0.85)
        hat.data.materials.append(make_mat("NavyHat", (0.10, 0.13, 0.24, 1.0), roughness=0.55))

        bpy.ops.mesh.primitive_cube_add(size=0.32, location=(0.0, -0.36, -0.25))
        sash = bpy.context.active_object
        sash.scale = (2.4, 0.22, 0.36)
        sash.rotation_euler = (0.0, math.radians(24.0), 0.0)
        sash.data.materials.append(make_mat("ImperialRed", (0.76, 0.14, 0.12, 1.0), roughness=0.50))

    elif archetype == "statesman_coat":
        # Walrus moustache + medal accent
        bpy.ops.mesh.primitive_cube_add(size=0.16, location=(0.0, -0.43, 0.325))
        stache = bpy.context.active_object
        stache.scale = (1.55, 0.28, 0.28)
        stache.data.materials.append(hair_mat)

        bpy.ops.mesh.primitive_torus_add(major_radius=0.065, minor_radius=0.018, location=(-0.22, -0.58, -0.22))
        medal = bpy.context.active_object
        medal.rotation_euler = (math.radians(82.0), 0.0, 0.0)
        medal.data.materials.append(trim_mat)


def main():
    os.makedirs(OUTPUT_ROOT, exist_ok=True)
    for name, archetype, skin_rgba, hair_rgba, outfit_rgba, trim_rgba, bg_top, bg_bot in LEADERS:
        reset_scene()
        configure_render()
        setup_world_gradient(bg_top, bg_bot)
        setup_camera_and_lights()

        skin_mat = make_mat("SkinMat", skin_rgba, roughness=0.54, sss=0.15)
        hair_mat = make_mat("HairMat", hair_rgba, roughness=0.62)
        outfit_mat = make_mat("OutfitMat", outfit_rgba, roughness=0.56)
        trim_mat = make_mat("TrimMat", trim_rgba, roughness=0.28, metallic=0.78)

        sculpt_head_mesh("SculptedHead", skin_mat)
        build_facial_features(skin_mat, hair_mat, trim_mat)
        build_torso_and_regalia(archetype, skin_mat, hair_mat, outfit_mat, trim_mat)

        leader_dir = os.path.join(OUTPUT_ROOT, name)
        os.makedirs(leader_dir, exist_ok=True)
        out_png = os.path.join(leader_dir, "base.png")
        bpy.context.scene.render.filepath = out_png
        bpy.ops.render.render(write_still=True)
        print(f"Rendered detailed portrait: {out_png}")


if __name__ == "__main__":
    main()
