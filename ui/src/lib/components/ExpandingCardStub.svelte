<script lang="ts">
	import type { CardStub } from '$lib/types/card';
	import type { DeckCardStub } from '$lib/types/deck';
	import CaretDownIcon from 'phosphor-svelte/lib/CaretDownIcon';

	const {
		card,
		amount,
		max,
		enforcemax = false,
		sizes = '100vw',
		onClick
	}: {
		card: CardStub | DeckCardStub;
		amount: number;
		max?: number;
		enforcemax?: boolean;
		sizes?: string;
		onClick: () => void;
	} = $props();
	const imageStack = $derived(
		card.printings
			.flatMap((p) => (p.imageFileNames.length > 0 ? p.imageFileNames[0] : []))
			.slice(0, 7)
	);
	let topLoaded = $state(false);

	const layerClass = 'col-start-1 row-start-1 h-full w-full rounded-md object-cover';

	function layerStyle(depth: number) {
		const level = imageStack.length - 1 - depth;
		return level > 0
			? `z-index: ${level}; transform: scale(${1 - level * 0.01}); transform-origin: top left;`
			: '';
	}

	function edgeOnlyUrl(imageName: string, width: number) {
		const right = Math.round(width * 0.05);
		const bottom = Math.round(((width * 908) / 650) * 0.05);
		return `/image/${width}x0/filters:image(f-${right}xf-${bottom}/color:ffffff,0,0)/${imageName}`;
	}
</script>

<div
	class="group flex flex-col items-center rounded-t-lg rounded-b-md border border-gray-300 bg-white pb-2 hover:drop-shadow-md active:bg-teal-50"
>
	<div class="flex flex-col items-center">
		{#if imageStack.length > 0}
			<button class="grid" onclick={onClick} aria-label="expand">
				<img
					loading="lazy"
					decoding="async"
					width="650"
					height="908"
					{sizes}
					srcset={`/image/250x0/${imageStack[0]} 250w, /image/650x0/${imageStack[0]} 650w`}
					src={`/image/${imageStack[0]}`}
					alt={card.name}
					class={[layerClass, 'group-hover:opacity-90']}
					style={layerStyle(0)}
					onload={() => (topLoaded = true)}
					onerror={() => (topLoaded = true)}
				/>
				{#if topLoaded}
					{#each imageStack.slice(1) as imageName, i (imageName)}
						<img
							fetchpriority="low"
							decoding="async"
							width="650"
							height="908"
							{sizes}
							srcset={`${edgeOnlyUrl(imageName, 250)} 250w, ${edgeOnlyUrl(imageName, 650)} 650w`}
							src={edgeOnlyUrl(imageName, 250)}
							alt=""
							class={layerClass}
							style={layerStyle(i + 1)}
						/>
					{/each}
				{/if}
			</button>
			<button class="flex flex-row items-center" onclick={onClick}>
				{card.printings.length} printings <CaretDownIcon></CaretDownIcon>
			</button>
		{/if}
	</div>
	<div class="flex grow flex-col items-center justify-center">
		<p
			class={[
				'inline-flex h-7.5 w-7.5 items-center justify-center rounded-md bg-slate-50 text-lg font-medium ring-1 ring-slate-300 ring-inset md:h-8.5 md:w-8.5',
				max != undefined && amount > max && enforcemax && 'text-red-500'
			]}
		>
			{amount}{max != undefined ? `/${max}` : ''}
		</p>
	</div>
</div>
