import { render } from "solid-js/web";
import { begin } from "./model/life.ts";
import { App } from "./ui/app.tsx";

render(() => {
	begin();
	return <App />;
}, document.getElementById("root")!);
