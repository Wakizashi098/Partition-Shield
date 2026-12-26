// ============================================================================
// exo-dome.vert — Общий вершинный шейдер для купола и эффектов (GLSL ES 2.0)
// Атрибут: a_position (vec2, диапазон -0.5 .. 0.5)
// u_extent — половина стороны квада в единицах радиуса купола (обычно 1.18,
// для вспышек попадания на маленьких куполах может быть больше, чтобы искры
// и линза удара помещались целиком).
// ============================================================================
attribute vec2 a_position;

uniform mat4 u_projTrans;
uniform vec2 u_center;
uniform float u_quadSize;
uniform float u_extent;

varying vec2 v_local;
varying vec2 v_uv;

void main(){
    v_uv = a_position + vec2(0.5);
    // Координаты в единицах радиуса купола (-u_extent .. u_extent)
    v_local = a_position * 2.0 * u_extent;
    vec2 world = u_center + a_position * u_quadSize;
    gl_Position = u_projTrans * vec4(world, 0.0, 1.0);
}
