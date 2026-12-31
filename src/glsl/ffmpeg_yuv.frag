#ifdef GL_ES
#define LOWP lowp
precision mediump float;
#else
#define LOWP
#endif
varying LOWP vec4 v_color;
varying vec2 v_texCoords;
uniform sampler2D u_texture;
uniform sampler2D u_textureU;
uniform sampler2D u_textureV;
uniform float u_yOffset;
uniform float u_yScale;
uniform float u_cScale;
uniform vec3 u_rCoeff;
uniform vec3 u_gCoeff;
uniform vec3 u_bCoeff;

void main() {
    float y = (texture2D(u_texture, v_texCoords).r - u_yOffset) * u_yScale;
    float u = (texture2D(u_textureU, v_texCoords).r - (128.0 / 255.0)) * u_cScale;
    float v = (texture2D(u_textureV, v_texCoords).r - (128.0 / 255.0)) * u_cScale;
    vec3 yuv = vec3(y, u, v);
    vec3 rgb = clamp(vec3(dot(u_rCoeff, yuv), dot(u_gCoeff, yuv), dot(u_bCoeff, yuv)), 0.0, 1.0);
    gl_FragColor = v_color * vec4(rgb, 1.0);
}
