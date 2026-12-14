#ifdef GL_ES
#define LOWP lowp
precision mediump float;
#else
#define LOWP
#endif
varying LOWP vec4 v_color;
varying vec2 v_texCoords;
uniform sampler2D u_texture;

void main() {
    vec4 c4 = texture2D(u_texture, v_texCoords);
    // The fourth byte aligns the upload. Video was opaque with the RGB texture.
    gl_FragColor = v_color * vec4(c4.b, c4.g, c4.r, 1.0);
}
