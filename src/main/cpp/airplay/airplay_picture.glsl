#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTex;
uniform samplerExternalOES sTex;
void main() {
    vec3 rgb = texture2D(sTex, vTex).rgb;
    // Operate on RGB after Android's YUV conversion. No second range expansion.
    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    vec3 color = mix(vec3(luma), rgb, 1.28);
    gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
