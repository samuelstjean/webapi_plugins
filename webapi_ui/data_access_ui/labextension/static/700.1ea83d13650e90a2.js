"use strict";(self.rspackChunkdata_access_ui=self.rspackChunkdata_access_ui||[]).push([[700],{646(e,a,t){var r=t(601),o=t.n(r),n=t(314),s=(t.n(n))()(o());s.push([e.id,`/*
 * The drawer the download page slides in from, over JupyterLab, and the
 * status bar item. The page itself (in the iframe) carries Vital's style;
 * the frame around it follows the JupyterLab theme.
 */

.data-access-drawer {
  position: fixed;
  inset: 0;
  z-index: 10000;
  pointer-events: none;
  visibility: hidden;
  /* Stay visible until the slide-out ends, then hide (keeps the page loaded). */
  transition: visibility 0s linear 0.25s;
}
.data-access-drawer.data-access-open {
  pointer-events: auto;
  visibility: visible;
  transition-delay: 0s;
}

.data-access-drawer-backdrop {
  position: absolute;
  inset: 0;
  background: rgb(15 23 30 / 0.35);
  opacity: 0;
  transition: opacity 0.25s ease;
}
.data-access-open .data-access-drawer-backdrop { opacity: 1; }

.data-access-drawer-panel {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  width: min(780px, 94vw);
  display: flex;
  flex-direction: column;
  background: var(--jp-layout-color1);
  box-shadow: -8px 0 32px rgb(20 34 46 / 0.18);
  transform: translateX(100%);
  transition: transform 0.25s ease;
  outline: none;
}
.data-access-open .data-access-drawer-panel { transform: translateX(0); }

.data-access-drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 8px 6px 16px;
  border-bottom: var(--jp-border-width) solid var(--jp-border-color2);
  font-family: var(--jp-ui-font-family);
  color: var(--jp-ui-font-color1);
}
.data-access-drawer-head h2 {
  margin: 0;
  font-size: var(--jp-ui-font-size2);
  font-weight: 600;
}
.data-access-drawer-close {
  border: 0;
  background: transparent;
  color: var(--jp-ui-font-color1);
  font-size: 22px;
  line-height: 1;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  cursor: pointer;
}
.data-access-drawer-close:hover { background: var(--jp-layout-color2); }
.data-access-drawer-close:focus-visible { outline: 2px solid var(--jp-brand-color1); }

.data-access-drawer-frame {
  flex: 1;
  width: 100%;
  border: 0;
  background: var(--jp-layout-color1);
}

@media (prefers-reduced-motion: reduce) {
  .data-access-drawer, .data-access-drawer-backdrop, .data-access-drawer-panel { transition: none; }
}

/* Status bar item */
.data-access-status {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 0 6px;
  cursor: pointer;
  font-family: var(--jp-ui-font-family);
  font-size: var(--jp-ui-font-size1);
  color: var(--jp-ui-font-color1);
}
.data-access-status:hover { background: var(--jp-layout-color2); }
.data-access-status.data-access-done { color: var(--jp-success-color1); font-weight: 600; }
.data-access-status.data-access-failed { color: var(--jp-error-color1); font-weight: 600; }
`,""]),t.d(a,{},{A:s})},314(e){e.exports=function(e){var a=[];return a.toString=function(){return this.map(function(a){var t="",r=void 0!==a[5];return a[4]&&(t+="@supports (".concat(a[4],") {")),a[2]&&(t+="@media ".concat(a[2]," {")),r&&(t+="@layer".concat(a[5].length>0?" ".concat(a[5]):""," {")),t+=e(a),r&&(t+="}"),a[2]&&(t+="}"),a[4]&&(t+="}"),t}).join("")},a.i=function(e,t,r,o,n){"string"==typeof e&&(e=[[null,e,void 0]]);var s={};if(r)for(var i=0;i<this.length;i++){var c=this[i][0];null!=c&&(s[c]=!0)}for(var d=0;d<e.length;d++){var l=[].concat(e[d]);r&&s[l[0]]||(void 0!==n&&(void 0===l[5]||(l[1]="@layer".concat(l[5].length>0?" ".concat(l[5]):""," {").concat(l[1],"}")),l[5]=n),t&&(l[2]&&(l[1]="@media ".concat(l[2]," {").concat(l[1],"}")),l[2]=t),o&&(l[4]?(l[1]="@supports (".concat(l[4],") {").concat(l[1],"}"),l[4]=o):l[4]="".concat(o)),a.push(l))}},a}},601(e){e.exports=function(e){return e[1]}},72(e){var a=[];function t(e){for(var t=-1,r=0;r<a.length;r++)if(a[r].identifier===e){t=r;break}return t}function r(e,r){for(var o={},n=[],s=0;s<e.length;s++){var i=e[s],c=r.base?i[0]+r.base:i[0],d=o[c]||0,l="".concat(c," ").concat(d);o[c]=d+1;var p=t(l),u={css:i[1],media:i[2],sourceMap:i[3],supports:i[4],layer:i[5]};if(-1!==p)a[p].references++,a[p].updater(u);else{var f=function(e,a){var t=a.domAPI(a);return t.update(e),function(a){a?(a.css!==e.css||a.media!==e.media||a.sourceMap!==e.sourceMap||a.supports!==e.supports||a.layer!==e.layer)&&t.update(e=a):t.remove()}}(u,r);r.byIndex=s,a.splice(s,0,{identifier:l,updater:f,references:1})}n.push(l)}return n}e.exports=function(e,o){var n=r(e=e||[],o=o||{});return function(e){e=e||[];for(var s=0;s<n.length;s++){var i=t(n[s]);a[i].references--}for(var c=r(e,o),d=0;d<n.length;d++){var l=t(n[d]);0===a[l].references&&(a[l].updater(),a.splice(l,1))}n=c}}},659(e){var a={};e.exports=function(e,t){var r=function(e){if(void 0===a[e]){var t=document.querySelector(e);if(window.HTMLIFrameElement&&t instanceof window.HTMLIFrameElement)try{t=t.contentDocument.head}catch(e){t=null}a[e]=t}return a[e]}(e);if(!r)throw Error("Couldn't find a style target. This probably means that the value for the 'insert' parameter is invalid.");r.appendChild(t)}},540(e){e.exports=function(e){var a=document.createElement("style");return e.setAttributes(a,e.attributes),e.insert(a,e.options),a}},56(e,a,t){e.exports=function(e){var a=t.nc;a&&e.setAttribute("nonce",a)}},825(e){e.exports=function(e){if("u"<typeof document)return{update:function(){},remove:function(){}};var a=e.insertStyleElement(e);return{update:function(t){var r,o,n;r="",t.supports&&(r+="@supports (".concat(t.supports,") {")),t.media&&(r+="@media ".concat(t.media," {")),(o=void 0!==t.layer)&&(r+="@layer".concat(t.layer.length>0?" ".concat(t.layer):""," {")),r+=t.css,o&&(r+="}"),t.media&&(r+="}"),t.supports&&(r+="}"),(n=t.sourceMap)&&"u">typeof btoa&&(r+="\n/*# sourceMappingURL=data:application/json;base64,".concat(btoa(unescape(encodeURIComponent(JSON.stringify(n))))," */")),e.styleTagTransform(r,a,e.options)},remove:function(){var e;null===(e=a).parentNode||e.parentNode.removeChild(e)}}}},113(e){e.exports=function(e,a){if(a.styleSheet)a.styleSheet.cssText=e;else{for(;a.firstChild;)a.removeChild(a.firstChild);a.appendChild(document.createTextNode(e))}}},959(e,a,t){var r=t(72),o=t.n(r),n=t(825),s=t.n(n),i=t(659),c=t.n(i),d=t(56),l=t.n(d),p=t(540),u=t.n(p),f=t(113),v=t.n(f),h=t(646),m={};m.styleTagTransform=v(),m.setAttributes=l(),m.insert=c().bind(null,"head"),m.domAPI=s(),m.insertStyleElement=u(),o()(h.A,m),h.A&&h.A.locals&&h.A.locals}}]);